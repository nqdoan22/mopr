package com.example.myapplication.debugseed;

import com.example.myapplication.core.constants.ExpenseStatus;
import com.example.myapplication.core.constants.InvoiceStatus;
import com.example.myapplication.core.constants.RoomStatus;
import com.example.myapplication.core.constants.TenantRoles;
import com.example.myapplication.core.constants.TicketStatus;
import com.example.myapplication.core.constants.WaterCalculationMode;
import com.example.myapplication.domain.Invoice;
import com.example.myapplication.features.chat.data.ChatLogic;
import com.example.myapplication.features.chat.data.ChatRepository;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tạo dữ liệu demo bằng chính Firebase SDK của app, không cần serviceAccountKey.
 *
 * Mọi thao tác đi qua firestore.rules như người dùng thật, nên phải đổi tài khoản giữa chừng:
 *   1. Khách thuê : tạo tài khoản để có uid
 *   2. Chủ trọ    : tạo khu trọ, nhà, phòng, hợp đồng, hoá đơn, tin nhắn và mã mời
 *   3. Khách thuê : từng người dùng mã mời vào phòng rồi gửi phần tin nhắn của mình
 *
 * Phải chạy ngoài main thread. Chạy lại sẽ ghi đè các document demo, không tạo trùng.
 */
public final class DemoSeeder {

    public static final String OWNER_EMAIL = "chutro@example.com";
    public static final String PASSWORD = "Demo@123456";

    public interface Logger {
        void log(String line);
    }

    private static final String HOUSE_ID = "seed_house_1";
    private static final int ELECTRIC = 3500;
    private static final int WATER = 15000;
    private static final int TRASH = 30000;
    private static final int INTERNET = 100000;
    private static final int PARKING = 100000;

    private final FirebaseAuth auth = FirebaseAuth.getInstance();
    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private final Logger logger;
    private final Timestamp now = Timestamp.now();

    private DocumentReference tenant;
    private int written;

    private static final class Renter {
        final String email;
        final String name;
        final String phone;
        final String idNumber;
        final int room;
        /** Người đứng tên hợp đồng của phòng; người còn lại là ở ghép. */
        final boolean representative;
        String uid;

        Renter(String email, String name, String phone, String idNumber, int room, boolean representative) {
            this.email = email;
            this.name = name;
            this.phone = phone;
            this.idNumber = idNumber;
            this.room = room;
            this.representative = representative;
        }
    }

    private final List<Renter> renters = Arrays.asList(
            new Renter("khachthue@example.com", "Trần Thị Khách", "0900000002", "000000000001", 101, true),
            new Renter("khachthue2@example.com", "Phạm Minh Anh", "0900000004", "000000000003", 101, false),
            new Renter("khachthue3@example.com", "Lê Văn Demo", "0900000003", "000000000002", 102, true),
            new Renter("khachthue4@example.com", "Võ Hoàng Nam", "0900000005", "000000000004", 201, true));

    public DemoSeeder(Logger logger) {
        this.logger = logger;
    }

    public void run(String ownerEmail, String ownerPassword) throws Exception {
        for (Renter renter : renters) {
            if (renter.email.equalsIgnoreCase(ownerEmail)) {
                throw new IllegalStateException(renter.email + " là tài khoản khách thuê, hãy nhập email khác.");
            }
        }
        try {
            logger.log("1/3 Tài khoản khách thuê...");
            Map<Renter, DocumentSnapshot> renterProfiles = new HashMap<>();
            for (Renter renter : renters) {
                renter.uid = signIn(renter.email, PASSWORD);
                renterProfiles.put(renter, await(user(renter.uid).get()));
            }

            logger.log("2/3 Chủ trọ tạo dữ liệu...");
            String ownerUid = signIn(ownerEmail, ownerPassword);
            String tenantId = "demo_" + ownerUid;
            tenant = db.collection("tenants").document(tenantId);
            DocumentSnapshot ownerProfile = await(user(ownerUid).get());
            requireFree(ownerEmail, ownerProfile, tenantId);
            for (Renter renter : renters) {
                requireFree(renter.email, renterProfiles.get(renter), tenantId);
            }

            String ownerName = textOr(ownerProfile.getString("fullName"), "Nguyễn Văn Chủ");
            createTenant(ownerUid);
            merge(user(ownerUid), map(
                    "uid", ownerUid, "email", ownerEmail, "fullName", ownerName,
                    "phoneNumber", textOr(ownerProfile.getString("phoneNumber"), "0900000001"),
                    "primaryRole", TenantRoles.OWNER, "activeTenantId", tenantId, "updatedAt", now));
            seedProperty();
            seedContracts();
            seedExpensesAndTicket(renters.get(0).uid);

            logger.log("  Trò chuyện mẫu...");
            List<ChatThread> threads = chatThreads(tenantId, ownerUid);
            createThreads(threads, ownerUid);
            publishChatProfile(ownerUid, ownerName);
            seedMessages(threads, ownerUid, ownerName);

            Map<Renter, String> inviteCodes = new HashMap<>();
            for (Renter renter : renters) {
                inviteCodes.put(renter, linkRenterOrInvite(ownerUid, renter));
            }

            logger.log("3/3 Khách thuê vào phòng...");
            for (Renter renter : renters) {
                joinAsRenter(renter, inviteCodes.get(renter), tenantId);
                publishChatProfile(renter.uid, renter.name);
                seedMessages(threads, renter.uid, renter.name);
            }

            logger.log("\nXONG: đã ghi " + written + " document.");
            logger.log("Chủ trọ: " + ownerEmail);
            for (Renter renter : renters) {
                logger.log("Phòng " + renter.room + ": " + renter.email + " (" + renter.name + ")");
            }
            logger.log("Mật khẩu khách thuê: " + PASSWORD);
        } finally {
            auth.signOut();
        }
    }

    private void joinAsRenter(Renter renter, String inviteCode, String tenantId) throws Exception {
        signIn(renter.email, PASSWORD);
        if (inviteCode != null) {
            Map<String, Object> member = renterMember(renter);
            member.put("inviteCode", inviteCode);
            set(tenant.collection("members").document(renter.uid), member);
            merge(tenant.collection("invites").document(inviteCode), map(
                    "status", "CLOSED", "remainingSlots", 0, "usageCount", 1, "updatedAt", now));
        }
        merge(user(renter.uid), map(
                "uid", renter.uid, "email", renter.email, "fullName", renter.name,
                "phoneNumber", renter.phone, "personalId", renter.idNumber,
                "primaryRole", TenantRoles.TENANT, "activeTenantId", tenantId,
                "activeContractMemberRole", memberRole(renter), "updatedAt", now));
    }

    // ------------------------------------------------------------ Tài khoản và khu trọ

    private String signIn(String email, String password) throws Exception {
        auth.signOut();
        try {
            return await(auth.createUserWithEmailAndPassword(email, password)).getUser().getUid();
        } catch (FirebaseAuthUserCollisionException e) {
            return await(auth.signInWithEmailAndPassword(email, password)).getUser().getUid();
        }
    }

    /** Không ghi đè tài khoản đang thuộc một khu trọ khác. */
    private void requireFree(String email, DocumentSnapshot profile, String tenantId) {
        String active = textOr(profile.getString("activeTenantId"), "");
        if (!active.isEmpty() && !active.equals(tenantId)) {
            throw new IllegalStateException(email + " đang thuộc khu trọ khác (" + active
                    + "). Dừng lại để không ghi đè.");
        }
    }

    private void createTenant(String ownerUid) throws Exception {
        DocumentReference member = tenant.collection("members").document(ownerUid);
        try {
            await(member.get());
            return; // đã có từ lần chạy trước
        } catch (FirebaseFirestoreException e) {
            // Rules từ chối đọc khi chưa là thành viên, tức là khu trọ chưa được tạo xong.
            if (e.getCode() != FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                throw e;
            }
        }
        try {
            set(tenant, map(
                    "name", "Nhà trọ Demo", "ownerUid", ownerUid, "timezone", "Asia/Ho_Chi_Minh",
                    "currency", "VND", "billingCycleDay", 1, "plan", "FREE", "maxRooms", 50,
                    "maxStaff", 3, "maxInvoicesPerMonth", 200, "createdAt", now));
        } catch (IllegalStateException e) {
            // Lần trước dừng giữa chừng: khu trọ đã có nhưng chưa có thành viên.
            // Nếu khu trọ thật sự chưa tạo được thì bước ghi thành viên ngay sau đây sẽ báo lỗi.
            logger.log("Khu trọ có thể đã có sẵn, thử tiếp tục...");
        }
        set(member, map(
                "uid", ownerUid, "role", TenantRoles.OWNER, "status", "ACTIVE",
                "assignedHouseIds", new ArrayList<String>(), "assignedRoomIds", new ArrayList<String>(),
                "createdAt", now, "updatedAt", now));
    }

    private static String memberRole(Renter renter) {
        return renter.representative ? "REPRESENTATIVE" : "OCCUPANT";
    }

    private Map<String, Object> renterMember(Renter renter) {
        return map(
                "uid", renter.uid, "role", TenantRoles.TENANT, "status", "ACTIVE",
                "roomId", roomId(renter.room), "contractId", contractId(renter.room),
                "assignedRoomIds", Arrays.asList(roomId(renter.room)), "assignedHouseIds", new ArrayList<String>(),
                "contractMemberRole", memberRole(renter), "primaryContact", renter.representative,
                "contractRepresentative", renter.representative, "createdAt", now, "updatedAt", now);
    }

    /** Khách đã là thành viên thì khôi phục lại, chưa thì tạo mã mời và trả về mã. */
    private String linkRenterOrInvite(String ownerUid, Renter renter) throws Exception {
        DocumentReference member = tenant.collection("members").document(renter.uid);
        if (await(member.get()).exists()) {
            merge(member, renterMember(renter));
            return null;
        }
        DocumentReference invite = tenant.collection("invites").document(); // mã ngẫu nhiên
        set(invite, map(
                "code", invite.getId(), "type", "ANONYMOUS", "role", TenantRoles.TENANT, "status", "PENDING",
                "roomId", roomId(renter.room), "contractId", contractId(renter.room),
                "totalSlots", 1, "remainingSlots", 1, "usageCount", 0,
                "createdAt", now, "updatedAt", now, "createdBy", ownerUid));
        return invite.getId();
    }

    // ------------------------------------------------------------ Nhà, phòng, hợp đồng, hoá đơn

    private void seedProperty() throws Exception {
        put("houses", HOUSE_ID, map(
                "houseName", "Nhà trọ Demo", "address", "1 Võ Văn Ngân, Thủ Đức, TP.HCM",
                "managerPhone", "0900000001", "note", "Dữ liệu demo",
                "bankName", "Vietcombank", "bankAccountNo", "0000000000", "bankAccountName", "TAI KHOAN DEMO",
                "billingReminderAt", "start_month",
                "electricityPrice", ELECTRIC, "electricityCalculationMethod", "kwh",
                "waterPrice", WATER, "waterCalculationMethod", WaterCalculationMode.METER,
                "trashPrice", TRASH, "trashUnit", "room",
                "internetPrice", INTERNET, "internetUnit", "room",
                "parkingPrice", PARKING, "parkingUnit", "vehicle",
                "createdAt", now, "updatedAt", now));
        room(101, 1, "Studio", 25, 3000000, RoomStatus.RENTED);
        room(102, 1, "Studio", 22, 2500000, RoomStatus.RENTED);
        room(103, 1, "1 phòng ngủ", 30, 3500000, RoomStatus.VACANT);
        room(201, 2, "Duplex", 35, 4500000, RoomStatus.RENTED);
    }

    private void room(int number, int floor, String type, int area, int rent, String status) throws Exception {
        put("rooms", roomId(number), map(
                "roomNumber", String.valueOf(number), "roomType", type, "area", area, "rentAmount", rent,
                "status", status, "houseId", HOUSE_ID, "houseName", "Nhà trọ Demo", "floor", floor,
                "maxOccupancy", 3, "amenities", Arrays.asList("Máy lạnh", "Gác lửng"),
                "description", "Phòng demo", "createdAt", now, "updatedAt", now));
    }

    private void seedContracts() throws Exception {
        contract(101, 3000000, 2, 1,
                new int[] { 100, 180, 265, 350 }, new int[] { 20, 26, 33, 40 }, InvoiceStatus.REPORTED);
        contract(102, 2500000, 1, 0,
                new int[] { 50, 110, 165, 220 }, new int[] { 10, 14, 18, 22 }, InvoiceStatus.UNREPORTED);
        contract(201, 4500000, 1, 1,
                new int[] { 200, 290, 370, 455 }, new int[] { 30, 37, 45, 52 }, InvoiceStatus.REPORTED);
        // Bản seeder cũ tạo cư dân phòng 102 chưa có tài khoản; xoá để không bị trùng người.
        write(tenant.collection("contractMembers").document("seed_member_102"),
                tenant.collection("contractMembers").document("seed_member_102").delete());
    }

    private void contract(int number, int rent, int memberCount, int vehicles, int[] electric, int[] water,
            String currentStatus) throws Exception {
        Renter representative = null;
        for (Renter renter : renters) {
            if (renter.room == number && renter.representative) {
                representative = renter;
            }
        }
        Calendar start = firstDayOfMonth(-2);
        Calendar end = firstDayOfMonth(-2 + 12);
        long startMs = start.getTimeInMillis();
        long nowMs = System.currentTimeMillis();

        put("contracts", contractId(number), map(
                "contractNumber", "DEMO-" + number, "fullName", representative.name,
                "phoneNumber", representative.phone, "personalId", representative.idNumber,
                "address", "", "roomId", roomId(number),
                "roomNumber", String.valueOf(number), "memberCount", memberCount,
                "rentalStartDate", dateText(start, 1), "contractDurationMonths", 12,
                "contractEndDate", dateText(end, 1), "contractEndTimestamp", end.getTimeInMillis(),
                "rentAmount", rent, "roomPrice", rent, "depositAmount", rent, "legacyDepositAmount", rent,
                "depositCollectionStatus", true, "showDepositOnInvoice", true, "showNoteOnInvoice", true,
                "remindOneMonthBefore", true, "billingReminderAt", "start_month",
                "billingStartPolicy", "current_month", "billingStartPeriod", period(start),
                "electricStartReading", electric[0], "waterStartReading", water[0],
                "hasParkingService", vehicles > 0, "vehicleCount", vehicles,
                "hasInternetService", true, "hasLaundryService", false,
                "contractStatus", "ACTIVE", "createdAt", startMs, "updatedAt", nowMs, "endedAt", null,
                "primaryContact", true, "contractRepresentative", true,
                "temporaryResident", true, "fullyDocumented", true, "note", "Hợp đồng demo",
                "representativeUid", representative.uid, "representativePhone", representative.phone));

        for (Renter renter : renters) {
            if (renter.room != number) {
                continue;
            }
            put("contractMembers", renter.uid, map(
                    "uid", renter.uid, "contractId", contractId(number), "roomId", roomId(number),
                    "roomNumber", String.valueOf(number), "fullName", renter.name,
                    "phoneNumber", renter.phone, "personalId", renter.idNumber,
                    "primaryContact", renter.representative, "contractRepresentative", renter.representative,
                    "temporaryResident", true, "temporaryAbsent", false, "fullyDocumented", true,
                    "accountLinked", true, "active", true, "createdAt", startMs, "updatedAt", nowMs));
        }

        // Hai tháng trước đã trả; tháng này theo currentStatus.
        for (int i = 0; i < 3; i++) {
            Calendar month = firstDayOfMonth(i - 2);
            String status = i < 2 ? InvoiceStatus.PAID : currentStatus;
            // Hoá đơn nháp chưa nhập số mới nên số cuối bằng số đầu, giống app tự tạo.
            int next = InvoiceStatus.UNREPORTED.equals(status) ? i : i + 1;
            invoice(number, month, status, rent, vehicles * PARKING,
                    electric[i], electric[next], water[i], water[next]);
        }
    }

    private void invoice(int number, Calendar month, String status, int rent, int parkingFee,
            int elecStart, int elecEnd, int waterStart, int waterEnd) throws Exception {
        Invoice calc = new Invoice(); // dùng đúng công thức tính tiền của app
        calc.setRentAmount(rent);
        calc.setElectricStartReading(elecStart);
        calc.setElectricEndReading(elecEnd);
        calc.setElectricUnitPrice(ELECTRIC);
        calc.setWaterStartReading(waterStart);
        calc.setWaterEndReading(waterEnd);
        calc.setWaterUnitPrice(WATER);
        calc.setTrashFee(TRASH);
        calc.setInternetFee(INTERNET);
        calc.setParkingFee(parkingFee);
        calc.calculateTotalAmount();
        double total = calc.getTotalAmount();

        // roomId_yyyyMM: đúng quy tắc chống trùng hoá đơn của app
        String key = String.format(Locale.US, "%1$tY%1$tm", month);
        String id = roomId(number) + "_" + key;
        boolean paid = InvoiceStatus.PAID.equals(status);

        Map<String, Object> invoice = map(
                "roomId", roomId(number), "contractId", contractId(number), "roomNumber", String.valueOf(number),
                "billingPeriod", period(month),
                "electricStartReading", elecStart, "electricEndReading", elecEnd, "electricUnitPrice", ELECTRIC,
                "waterStartReading", waterStart, "waterEndReading", waterEnd, "waterUnitPrice", WATER,
                "trashFee", TRASH, "internetFee", INTERNET, "wifiFee", INTERNET, "parkingFee", parkingFee,
                "otherFee", 0, "rentAmount", rent, "totalAmount", total, "status", status,
                "ownerNote", "", "transferProofPending", false, "createdAt", now, "updatedAt", now);
        if (paid) {
            Calendar paidOn = (Calendar) month.clone();
            paidOn.set(Calendar.DAY_OF_MONTH, 28);
            invoice.put("paymentDate", new Timestamp(paidOn.getTime()));
        }
        put("invoices", id, invoice);
        put("meterReadings", id, map(
                "roomId", roomId(number), "period", period(month), "periodKey", key,
                "elecStart", elecStart, "elecEnd", elecEnd, "waterStart", waterStart, "waterEnd", waterEnd));
        if (paid) {
            put("payments", "seed_payment_" + number + "_" + key, map(
                    "invoiceId", id, "roomId", roomId(number), "amount", total, "method", "CASH",
                    "paidAt", dateText(month, 28), "note", "Thu tiền mặt"));
        }
        logger.log("  Phòng " + number + " kỳ " + period(month) + ": " + status + " "
                + String.format(Locale.US, "%,.0f", total) + "đ");
    }

    private void seedExpensesAndTicket(String renterUid) throws Exception {
        expense("seed_expense_1", "Sửa máy bơm", 450000, firstDayOfMonth(-1), ExpenseStatus.PAID);
        expense("seed_expense_2", "Tiền vệ sinh", 300000, firstDayOfMonth(0), ExpenseStatus.PAID);
        expense("seed_expense_3", "Thay bóng đèn", 120000, firstDayOfMonth(0), ExpenseStatus.PENDING);
        put("tickets", "seed_ticket_1", map(
                "roomId", roomId(101), "title", "Vòi nước bị rò",
                "description", "Vòi nước nhà vệ sinh bị rò nước.", "status", TicketStatus.OPEN,
                "createdBy", renterUid, "createdAt", now, "updatedAt", now));
    }

    private void expense(String id, String category, int amount, Calendar month, String status) throws Exception {
        put("expenses", id, map(
                "category", category, "amount", amount, "paidAt", dateText(month, 1),
                "periodMonth", period(month), "status", status, "houseId", HOUSE_ID,
                "note", "Dữ liệu demo", "createdAt", new Timestamp(month.getTime())));
    }

    // ------------------------------------------------------------ Chat

    /** Người gửi: 0 là chủ trọ, 1..n là khách thuê theo thứ tự trong danh sách renters. */
    private static final class Line {
        final int sender;
        final int minutesAgo;
        final String text;
        String senderUid;

        Line(int sender, int minutesAgo, String text) {
            this.sender = sender;
            this.minutesAgo = minutesAgo;
            this.text = text;
        }
    }

    private static final class ChatThread {
        final String id;
        final String type;
        final String roomId;
        final String title;
        final List<String> participants;
        final List<Line> lines;

        ChatThread(String id, String type, String roomId, String title, List<String> participants, Line... lines) {
            this.id = id;
            this.type = type;
            this.roomId = roomId;
            this.title = title;
            this.participants = participants;
            this.lines = Arrays.asList(lines);
        }
    }

    private static final int OWNER = 0;
    private static final int KHACH = 1;
    private static final int ANH = 2;
    private static final int DEMO = 3;
    private static final int NAM = 4;

    private static Line line(int sender, int minutesAgo, String text) {
        return new Line(sender, minutesAgo, text);
    }

    /** Nội dung mẫu; ID cuộc trò chuyện theo đúng quy tắc trong ChatLogic. */
    private List<ChatThread> chatThreads(String tenantId, String ownerUid) {
        List<ChatThread> threads = new ArrayList<>();
        threads.add(new ChatThread(ChatLogic.houseConversationId(tenantId), ChatLogic.TYPE_HOUSE, null,
                "Cả căn nhà", participants(ownerUid, 0),
                line(OWNER, 4320, "Chào mừng mọi người đến với Nhà trọ Demo. Đây là nhóm chung của cả nhà."),
                line(KHACH, 4310, "Dạ em chào anh và mọi người ạ."),
                line(DEMO, 4300, "Chào cả nhà, mình ở phòng 102."),
                line(NAM, 4290, "Em là Nam phòng 201, mới chuyển tới ạ."),
                line(OWNER, 2880, "Chào cả nhà, sáng Chủ nhật này từ 8h đến 10h sẽ cắt nước để vệ sinh bồn."),
                line(KHACH, 2865, "Dạ em biết rồi, em sẽ hứng sẵn nước ạ."),
                line(DEMO, 2850, "Cắt cả nước nóng luôn hả anh?"),
                line(OWNER, 2840, "Đúng rồi em, toàn bộ nước trong nhà."),
                line(OWNER, 1500, "Mọi người nhớ để xe gọn vào bên trái cổng giúp mình nhé."),
                line(KHACH, 1490, "Vâng ạ."),
                line(NAM, 1485, "Dạ em sẽ để ý ạ."),
                line(ANH, 700, "Anh ơi wifi tầng 1 tối qua chập chờn quá."),
                line(DEMO, 690, "Phòng mình cũng bị, khoảng 9h tối."),
                line(OWNER, 660, "Anh đã báo nhà mạng, chiều nay họ qua kiểm tra."),
                line(ANH, 650, "Dạ em cảm ơn anh."),
                line(OWNER, 180, "Wifi đã sửa xong, mọi người thử lại nhé."),
                line(NAM, 170, "Ổn rồi anh ơi.")));

        threads.add(roomThread(ownerUid, 101,
                line(ANH, 1600, "Tối nay ai nấu cơm vậy?"),
                line(KHACH, 1590, "Để mình nấu, bạn mua giúp mình ít rau nhé."),
                line(ANH, 1585, "Ok, mình ghé chợ lúc 5 giờ."),
                line(OWNER, 900, "Hai em nhớ tắt máy lạnh khi ra ngoài nhé."),
                line(ANH, 890, "Dạ vâng anh."),
                line(KHACH, 320, "Anh ơi, vòi nước nhà vệ sinh phòng em bị rò ạ."),
                line(OWNER, 305, "Anh nhận được báo cáo rồi, chiều nay anh qua xem."),
                line(KHACH, 300, "Dạ khoảng mấy giờ anh qua được ạ?"),
                line(OWNER, 290, "Tầm 5 giờ chiều em nhé."),
                line(ANH, 280, "Lúc đó em ở phòng, anh cứ gõ cửa ạ."),
                line(OWNER, 120, "Anh thay ron mới rồi, hai em theo dõi giúp anh."),
                line(KHACH, 110, "Dạ hết rò rồi ạ, em cảm ơn anh.")));

        threads.add(roomThread(ownerUid, 102,
                line(OWNER, 2000, "Em ơi, tuần này anh qua ghi số điện nước nhé."),
                line(DEMO, 1980, "Dạ anh qua sau 6 giờ tối giúp em."),
                line(OWNER, 1970, "Ok em."),
                line(DEMO, 400, "Anh ơi bóng đèn ban công bị cháy rồi."),
                line(OWNER, 380, "Để anh mang bóng mới qua thay."),
                line(DEMO, 370, "Dạ em cảm ơn anh.")));

        threads.add(roomThread(ownerUid, 201,
                line(NAM, 1400, "Anh ơi phòng em có được nuôi mèo không ạ?"),
                line(OWNER, 1380, "Được em, miễn là giữ vệ sinh và không ồn."),
                line(NAM, 1375, "Dạ em hiểu rồi."),
                line(OWNER, 500, "Em nhận chìa khoá cổng dự phòng chưa?"),
                line(NAM, 490, "Dạ chưa anh."),
                line(OWNER, 480, "Tối anh đưa cho.")));

        threads.add(privateThread(ownerUid, KHACH,
                line(OWNER, 60, "Anh vừa gửi hoá đơn tháng này nhé."),
                line(KHACH, 52, "Dạ em nhận được rồi ạ."),
                line(KHACH, 50, "Em chuyển khoản vào cuối tuần được không anh?"),
                line(OWNER, 45, "Được em, chuyển xong chụp lại giúp anh nhé."),
                line(KHACH, 40, "Dạ vâng ạ.")));
        threads.add(privateThread(ownerUid, ANH,
                line(ANH, 240, "Anh ơi em muốn đăng ký thêm một xe máy."),
                line(OWNER, 230, "Được em, phí gửi xe 100.000đ mỗi tháng."),
                line(ANH, 225, "Dạ anh tính vào hoá đơn tháng sau giúp em."),
                line(OWNER, 220, "Ok, em gửi anh biển số nhé."),
                line(ANH, 210, "Biển số 59X1-000.00 ạ.")));
        threads.add(privateThread(ownerUid, DEMO,
                line(OWNER, 1000, "Hợp đồng của em còn hơn 9 tháng, có gì thay đổi cứ báo anh."),
                line(DEMO, 990, "Dạ, em tính ở lâu dài anh ạ."),
                line(OWNER, 980, "Vậy thì tốt quá."),
                line(DEMO, 30, "Anh ơi tiền nước tháng này tính sao ạ?"),
                line(DEMO, 28, "Em thấy hoá đơn chưa có số.")));
        threads.add(privateThread(ownerUid, NAM,
                line(NAM, 150, "Anh ơi em gửi lại ảnh căn cước sau nhé."),
                line(OWNER, 140, "Ừ em, trong tuần này giúp anh để làm tạm trú."),
                line(NAM, 135, "Dạ thứ Sáu em gửi ạ."),
                line(OWNER, 20, "Em nhớ gửi nhé, anh sắp đi nộp hồ sơ.")));

        for (ChatThread thread : threads) {
            for (Line line : thread.lines) {
                line.senderUid = line.sender == OWNER ? ownerUid : renters.get(line.sender - 1).uid;
            }
        }
        return threads;
    }

    /** Chủ trọ cùng khách của một phòng; room = 0 nghĩa là tất cả khách. */
    private List<String> participants(String ownerUid, int room) {
        List<String> result = new ArrayList<>();
        result.add(ownerUid);
        for (Renter renter : renters) {
            if (room == 0 || renter.room == room) {
                result.add(renter.uid);
            }
        }
        return result;
    }

    private ChatThread roomThread(String ownerUid, int room, Line... lines) {
        return new ChatThread(ChatLogic.roomConversationId(roomId(room)), ChatLogic.TYPE_ROOM, roomId(room),
                "Phòng " + room, participants(ownerUid, room), lines);
    }

    private ChatThread privateThread(String ownerUid, int who, Line... lines) {
        Renter renter = renters.get(who - 1);
        return new ChatThread(ChatLogic.privateConversationId(ownerUid, renter.uid), ChatLogic.TYPE_PRIVATE, null,
                "Chủ trọ - Phòng " + renter.room, ChatLogic.privateParticipants(ownerUid, renter.uid), lines);
    }

    /** Chủ trọ tạo cuộc trò chuyện còn thiếu; cái đã có thì bổ sung người tham gia. */
    private void createThreads(List<ChatThread> threads, String ownerUid) throws Exception {
        for (ChatThread thread : threads) {
            DocumentReference ref = tenant.collection("chat_conversations").document(thread.id);
            DocumentSnapshot existing = await(ref.get());
            if (!existing.exists()) {
                set(ref, map(
                        "type", thread.type, "roomId", thread.roomId, "participantIds", thread.participants,
                        "displayName", thread.title, "createdBy", ownerUid,
                        "createdAt", now, "updatedAt", now, "lastMessage", ""));
                continue;
            }
            if (ChatLogic.TYPE_PRIVATE.equals(thread.type)) {
                continue;
            }
            List<String> current = ChatRepository.participantsOf(existing);
            if (!current.containsAll(thread.participants)) {
                for (String uid : thread.participants) {
                    if (!current.contains(uid)) {
                        current.add(uid);
                    }
                }
                merge(ref, map("participantIds", current, "updatedAt", now));
            }
        }
    }

    private void publishChatProfile(String uid, String name) throws Exception {
        set(tenant.collection("chatProfiles").document(uid),
                map("uid", uid, "displayName", name, "updatedAt", now));
    }

    /**
     * Rules chỉ cho gửi tin dưới tên chính mình nên mỗi tài khoản ghi phần của mình; thứ tự hội thoại
     * do createdAt quyết định. Tin đã có (cùng người gửi, cùng nội dung) được bỏ qua khi chạy lại.
     */
    private void seedMessages(List<ChatThread> threads, String senderUid, String senderName) throws Exception {
        for (ChatThread thread : threads) {
            if (!thread.participants.contains(senderUid)) {
                continue;
            }
            DocumentReference ref = tenant.collection("chat_conversations").document(thread.id);
            // App chủ trọ đang mở có thể vừa đồng bộ lại nhóm và bỏ sót khách: tự tham gia lại.
            if (!ChatLogic.TYPE_PRIVATE.equals(thread.type)
                    && !ChatRepository.participantsOf(read(ref.get(), ref.getPath())).contains(senderUid)) {
                merge(ref, map("participantIds", FieldValue.arrayUnion(senderUid), "updatedAt", now));
            }

            Set<String> sent = new HashSet<>();
            String messagesPath = ref.getPath() + "/messages";
            for (DocumentSnapshot doc : read(ref.collection("messages").get(), messagesPath).getDocuments()) {
                if (senderUid.equals(doc.getString("senderId"))) {
                    sent.add(doc.getString("text"));
                }
            }

            Timestamp newestAt = null;
            String newestText = null;
            for (Line line : thread.lines) {
                if (!senderUid.equals(line.senderUid) || sent.contains(line.text)) {
                    continue;
                }
                Timestamp sentAt = new Timestamp(new Date(now.toDate().getTime() - line.minutesAgo * 60_000L));
                set(ref.collection("messages").document(), map(
                        "senderId", senderUid, "senderName", senderName, "text", line.text, "createdAt", sentAt));
                if (newestAt == null || sentAt.compareTo(newestAt) > 0) {
                    newestAt = sentAt;
                    newestText = line.text;
                }
            }

            if (newestAt == null) {
                continue;
            }
            Timestamp lastAt = read(ref.get(), ref.getPath()).getTimestamp("lastMessageAt");
            if (lastAt == null || newestAt.compareTo(lastAt) > 0) {
                merge(ref, map("lastMessage", newestText, "lastSenderId", senderUid,
                        "lastMessageAt", newestAt, "updatedAt", newestAt));
            }
        }
    }

    // ------------------------------------------------------------ Tiện ích

    private static String roomId(int number) {
        return "seed_room_" + number;
    }

    private static String contractId(int number) {
        return "seed_contract_" + number;
    }

    private static Calendar firstDayOfMonth(int offset) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.MONTH, offset);
        return c;
    }

    private static String period(Calendar month) {
        return String.format(Locale.US, "%1$tm/%1$tY", month);
    }

    private static String dateText(Calendar month, int day) {
        return String.format(Locale.US, "%02d/%s", day, period(month));
    }

    private static String textOr(String value, String fallback) {
        return value == null || value.trim().isEmpty() ? fallback : value.trim();
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> result = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    private DocumentReference user(String uid) {
        return db.collection("users").document(uid);
    }

    private void put(String collection, String id, Map<String, Object> data) throws Exception {
        set(tenant.collection(collection).document(id), data);
    }

    private void set(DocumentReference ref, Map<String, Object> data) throws Exception {
        write(ref, ref.set(data));
    }

    private void merge(DocumentReference ref, Map<String, Object> data) throws Exception {
        write(ref, ref.set(data, SetOptions.merge()));
    }

    private void write(DocumentReference ref, Task<Void> task) throws Exception {
        try {
            await(task);
            written++;
        } catch (FirebaseFirestoreException e) {
            throw new IllegalStateException("Không ghi được " + ref.getPath() + " (" + e.getCode() + ")", e);
        }
    }

    /** Như await, nhưng lỗi đọc cũng chỉ rõ đường dẫn. */
    private static <T> T read(Task<T> task, String path) throws Exception {
        try {
            return await(task);
        } catch (FirebaseFirestoreException e) {
            throw new IllegalStateException("Không đọc được " + path + " (" + e.getCode() + ")", e);
        }
    }

    private static <T> T await(Task<T> task) throws Exception {
        try {
            return Tasks.await(task, 30, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }

    public static String explain(Exception e) {
        if (e instanceof TimeoutException) {
            return "Quá 30 giây không có phản hồi. Kiểm tra mạng và xem project đã tạo Firestore Database chưa.";
        }
        String message = String.valueOf(e.getMessage());
        if (message.contains("CONFIGURATION_NOT_FOUND") || message.contains("OPERATION_NOT_ALLOWED")) {
            return "Chưa bật Authentication > Sign-in method > Email/Password trên Firebase Console.";
        }
        if (message.contains("PERMISSION_DENIED")) {
            return message + "\nRules trên Firebase Console có thể khác file firestore.rules của dự án.";
        }
        return message;
    }
}
