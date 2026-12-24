package com.example.myapplication.debugseed;

import com.example.myapplication.core.constants.ExpenseStatus;
import com.example.myapplication.core.constants.InvoiceStatus;
import com.example.myapplication.core.constants.RoomStatus;
import com.example.myapplication.core.constants.TenantRoles;
import com.example.myapplication.core.constants.TicketStatus;
import com.example.myapplication.core.constants.WaterCalculationMode;
import com.example.myapplication.domain.Invoice;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.Timestamp;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tạo dữ liệu demo bằng chính Firebase SDK của app, không cần serviceAccountKey.
 *
 * Mọi thao tác đi qua firestore.rules như người dùng thật, nên phải đổi tài khoản giữa chừng:
 *   1. Khách thuê : tạo tài khoản để có uid
 *   2. Chủ trọ    : tạo khu trọ, nhà, phòng, hợp đồng, hoá đơn... và mã mời
 *   3. Khách thuê : dùng mã mời để vào phòng 101
 *
 * Phải chạy ngoài main thread. Chạy lại sẽ ghi đè các document demo, không tạo trùng.
 */
public final class DemoSeeder {

    public static final String OWNER_EMAIL = "chutro@example.com";
    public static final String RENTER_EMAIL = "khachthue@example.com";
    public static final String PASSWORD = "Demo@123456";

    public interface Logger {
        void log(String line);
    }

    private static final String HOUSE_ID = "seed_house_1";
    private static final String RENTER_NAME = "Trần Thị Khách";
    private static final String RENTER_PHONE = "0900000002";
    private static final String RENTER_ID_NUMBER = "000000000001";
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

    public DemoSeeder(Logger logger) {
        this.logger = logger;
    }

    public void run(String ownerEmail, String ownerPassword) throws Exception {
        if (RENTER_EMAIL.equalsIgnoreCase(ownerEmail)) {
            throw new IllegalStateException(RENTER_EMAIL + " là tài khoản khách thuê, hãy nhập email khác.");
        }
        try {
            logger.log("1/3 Tài khoản khách thuê...");
            String renterUid = signIn(RENTER_EMAIL, PASSWORD);
            DocumentSnapshot renterProfile = await(user(renterUid).get());

            logger.log("2/3 Chủ trọ tạo dữ liệu...");
            String ownerUid = signIn(ownerEmail, ownerPassword);
            String tenantId = "demo_" + ownerUid;
            tenant = db.collection("tenants").document(tenantId);
            DocumentSnapshot ownerProfile = await(user(ownerUid).get());
            requireFree(ownerEmail, ownerProfile, tenantId);
            requireFree(RENTER_EMAIL, renterProfile, tenantId);

            String ownerName = textOr(ownerProfile.getString("fullName"), "Nguyễn Văn Chủ");
            createTenant(ownerUid);
            merge(user(ownerUid), map(
                    "uid", ownerUid, "email", ownerEmail, "fullName", ownerName,
                    "phoneNumber", textOr(ownerProfile.getString("phoneNumber"), "0900000001"),
                    "primaryRole", TenantRoles.OWNER, "activeTenantId", tenantId, "updatedAt", now));
            seedProperty();
            seedContracts(renterUid);
            seedExpensesAndTicket(renterUid);
            boolean newChat = createChat(ownerUid, ownerName, renterUid);
            String inviteCode = linkRenterOrInvite(ownerUid, renterUid);

            logger.log("3/3 Khách thuê vào phòng 101...");
            signIn(RENTER_EMAIL, PASSWORD);
            if (inviteCode != null) {
                Map<String, Object> member = renterMember(renterUid);
                member.put("inviteCode", inviteCode);
                set(tenant.collection("members").document(renterUid), member);
                merge(tenant.collection("invites").document(inviteCode), map(
                        "status", "CLOSED", "remainingSlots", 0, "usageCount", 1, "updatedAt", now));
            }
            merge(user(renterUid), map(
                    "uid", renterUid, "email", RENTER_EMAIL, "fullName", RENTER_NAME,
                    "phoneNumber", RENTER_PHONE, "personalId", RENTER_ID_NUMBER,
                    "primaryRole", TenantRoles.TENANT, "activeTenantId", tenantId,
                    "activeContractMemberRole", "REPRESENTATIVE", "updatedAt", now));
            if (newChat) {
                sendMessage(ownerUid, renterUid, renterUid, RENTER_NAME, "Dạ em nhận được rồi ạ.");
            }

            logger.log("\nXONG: đã ghi " + written + " document.");
            logger.log("Chủ trọ: " + ownerEmail);
            logger.log("Khách thuê: " + RENTER_EMAIL + " / " + PASSWORD);
        } finally {
            auth.signOut();
        }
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

    private Map<String, Object> renterMember(String renterUid) {
        return map(
                "uid", renterUid, "role", TenantRoles.TENANT, "status", "ACTIVE",
                "roomId", roomId(101), "contractId", contractId(101),
                "assignedRoomIds", Arrays.asList(roomId(101)), "assignedHouseIds", new ArrayList<String>(),
                "contractMemberRole", "REPRESENTATIVE", "primaryContact", true, "contractRepresentative", true,
                "createdAt", now, "updatedAt", now);
    }

    /** Khách đã là thành viên thì khôi phục lại, chưa thì tạo mã mời và trả về mã. */
    private String linkRenterOrInvite(String ownerUid, String renterUid) throws Exception {
        DocumentReference member = tenant.collection("members").document(renterUid);
        if (await(member.get()).exists()) {
            merge(member, renterMember(renterUid));
            return null;
        }
        DocumentReference invite = tenant.collection("invites").document(); // mã ngẫu nhiên
        set(invite, map(
                "code", invite.getId(), "type", "ANONYMOUS", "role", TenantRoles.TENANT, "status", "PENDING",
                "roomId", roomId(101), "contractId", contractId(101),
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
        room(201, 2, "Duplex", 35, 4500000, RoomStatus.VACANT);
    }

    private void room(int number, int floor, String type, int area, int rent, String status) throws Exception {
        put("rooms", roomId(number), map(
                "roomNumber", String.valueOf(number), "roomType", type, "area", area, "rentAmount", rent,
                "status", status, "houseId", HOUSE_ID, "houseName", "Nhà trọ Demo", "floor", floor,
                "maxOccupancy", 3, "amenities", Arrays.asList("Máy lạnh", "Gác lửng"),
                "description", "Phòng demo", "createdAt", now, "updatedAt", now));
    }

    private void seedContracts(String renterUid) throws Exception {
        contract(101, renterUid, RENTER_NAME, RENTER_PHONE, RENTER_ID_NUMBER, 3000000, 2, 1,
                new int[] { 100, 180, 265, 350 }, new int[] { 20, 26, 33, 40 }, InvoiceStatus.REPORTED);
        contract(102, null, "Lê Văn Demo", "0900000003", "000000000002", 2500000, 1, 0,
                new int[] { 50, 110, 165, 220 }, new int[] { 10, 14, 18, 22 }, InvoiceStatus.UNREPORTED);
    }

    private void contract(int number, String uid, String name, String phone, String idNumber, int rent,
            int memberCount, int vehicles, int[] electric, int[] water, String currentStatus) throws Exception {
        Calendar start = firstDayOfMonth(-2);
        Calendar end = firstDayOfMonth(-2 + 12);
        long startMs = start.getTimeInMillis();
        long nowMs = System.currentTimeMillis();

        Map<String, Object> contract = map(
                "contractNumber", "DEMO-" + number, "fullName", name, "phoneNumber", phone,
                "personalId", idNumber, "address", "", "roomId", roomId(number),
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
                "temporaryResident", true, "fullyDocumented", true, "note", "Hợp đồng demo");
        Map<String, Object> member = map(
                "contractId", contractId(number), "roomId", roomId(number), "roomNumber", String.valueOf(number),
                "fullName", name, "phoneNumber", phone, "personalId", idNumber,
                "primaryContact", true, "contractRepresentative", true, "temporaryResident", true,
                "temporaryAbsent", false, "fullyDocumented", true, "accountLinked", uid != null,
                "active", true, "createdAt", startMs, "updatedAt", nowMs);
        if (uid != null) {
            contract.put("representativeUid", uid);
            contract.put("representativePhone", phone);
            member.put("uid", uid);
        }
        put("contracts", contractId(number), contract);
        put("contractMembers", uid != null ? uid : "seed_member_" + number, member);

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

    /** Trả về true nếu vừa tạo mới. Rules không cho sửa tin nhắn cũ nên chỉ gửi khi tạo mới. */
    private boolean createChat(String ownerUid, String ownerName, String renterUid) throws Exception {
        List<String> pair = pair(ownerUid, renterUid);
        DocumentReference chat = chat(ownerUid, renterUid);
        // Dùng truy vấn vì rules từ chối đọc thẳng một cuộc trò chuyện chưa tồn tại.
        for (DocumentSnapshot doc : await(tenant.collection("chat_conversations")
                .whereArrayContains("participantIds", ownerUid).get()).getDocuments()) {
            if (doc.getId().equals(chat.getId())) {
                return false;
            }
        }
        set(chat, map(
                "type", "PRIVATE", "roomId", null, "participantIds", pair,
                "displayName", "Chủ trọ - Phòng 101", "createdBy", ownerUid,
                "createdAt", now, "updatedAt", now, "lastMessage", ""));
        sendMessage(ownerUid, renterUid, ownerUid, ownerName, "Anh vừa gửi hoá đơn tháng này nhé.");
        return true;
    }

    private void sendMessage(String ownerUid, String renterUid, String senderUid, String senderName, String text)
            throws Exception {
        DocumentReference chat = chat(ownerUid, renterUid);
        Timestamp sentAt = Timestamp.now();
        set(chat.collection("messages").document(), map(
                "senderId", senderUid, "senderName", senderName, "text", text, "createdAt", sentAt));
        merge(chat, map("lastMessage", text, "lastSenderId", senderUid, "lastMessageAt", sentAt, "updatedAt", sentAt));
    }

    /** Thứ tự và ID giống ChatHubActivity.ensurePrivateConversation. */
    private static List<String> pair(String a, String b) {
        return a.compareTo(b) <= 0 ? Arrays.asList(a, b) : Arrays.asList(b, a);
    }

    private DocumentReference chat(String a, String b) {
        List<String> pair = pair(a, b);
        return tenant.collection("chat_conversations").document("private_" + pair.get(0) + "_" + pair.get(1));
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
