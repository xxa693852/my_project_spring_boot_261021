package student.jia.my_project_spring_boot_261021;

import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import student.jia.my_project_spring_boot_261021.service.NewebPayService;
import student.jia.my_project_spring_boot_261021.service.PaymentLifecycle;
import student.jia.my_project_spring_boot_261021.repository.PaymentRepository;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import student.jia.my_project_spring_boot_261021.service.EventReminderDelivery;
import student.jia.my_project_spring_boot_261021.service.CancellationNotificationDelivery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import student.jia.my_project_spring_boot_261021.constant.AuthOwnerTypes;
import student.jia.my_project_spring_boot_261021.constant.ResponseMessages;
import student.jia.my_project_spring_boot_261021.entity.AuthToken;
import student.jia.my_project_spring_boot_261021.entity.Event;
import student.jia.my_project_spring_boot_261021.entity.Member;
import student.jia.my_project_spring_boot_261021.entity.Registration;
import student.jia.my_project_spring_boot_261021.repository.AuthTokenRepository;
import student.jia.my_project_spring_boot_261021.repository.EventRepository;
import student.jia.my_project_spring_boot_261021.repository.MemberRepository;
import student.jia.my_project_spring_boot_261021.repository.RegistrationRepository;
import student.jia.my_project_spring_boot_261021.request.MemberLoginRequest;
import student.jia.my_project_spring_boot_261021.request.MemberPasswordUpdateRequest;
import student.jia.my_project_spring_boot_261021.request.MemberRegisterRequest;
import student.jia.my_project_spring_boot_261021.request.MemberUpdateRequest;
import student.jia.my_project_spring_boot_261021.response.RegistrationResponse;
import student.jia.my_project_spring_boot_261021.response.TokenResponse;
import student.jia.my_project_spring_boot_261021.service.JwtService;
import student.jia.my_project_spring_boot_261021.service.MemberService;
import student.jia.my_project_spring_boot_261021.service.RegistrationService;

import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

// 使用真實 Spring 元件與 MySQL；每個測試結束後，Spring 會回滾測試交易。
// MockMvc 經過實際 Controller、Interceptor 與 ExceptionHandler，但不開放網路服務埠。
@SpringBootTest(properties = {"spring.jpa.show-sql=false", "app.cancellation-notifications.enabled=true"})
@Transactional
class DatabaseIntegrationTests {
    private static final String PASSWORD = "TestPassword123!";

    @Autowired private WebApplicationContext context;
    @Autowired private EntityManager entityManager;
    @Autowired private MemberService memberService;
    @Autowired private RegistrationService registrationService;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private MemberRepository members;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EventRepository events;
    @Autowired private RegistrationRepository registrations;
    @Autowired private AuthTokenRepository tokens;

    @Autowired private PaymentRepository payments;
    @Autowired private PaymentLifecycle paymentLifecycle;
    private static final String TEST_MERCHANT = "MSDEMO";
    private static final String TEST_KEY = "00000000000000000000000000000000";
    private static final String TEST_IV = "0000000000000000";

    @Test
    void paymentHoldRepeatsWithoutExtensionAndExpiresWithoutOverselling() throws Exception {
        Member first = createMember();
        Member second = createMember();
        Event event = createEvent(first.getId(), 1);
        event.setRegistrationFee(350);
        reloadFromDatabase();

        var firstHold = registrationService.reserveForPayment(first.getId(), event.getId(), TEST_MERCHANT, 350);
        var reopened = registrationService.reserveForPayment(first.getId(), event.getId(), TEST_MERCHANT, 350);
        assertEquals(firstHold.payment().getMerchantOrderNo(), reopened.payment().getMerchantOrderNo());
        assertEquals(firstHold.expiresAt(), reopened.expiresAt());
        assertThrows(IllegalArgumentException.class,
                () -> registrationService.reserveForPayment(second.getId(), event.getId(), TEST_MERCHANT, 350));

        Event overlapping = createEvent(first.getId(), 1);
        overlapping.setStartAt(event.getStartAt());
        overlapping.setEndAt(event.getEndAt());
        reloadFromDatabase();
        assertThrows(student.jia.my_project_spring_boot_261021.exception.RegistrationConflictException.class,
                () -> registrationService.register(first.getId(), overlapping.getId()));

        // 模擬逾時，讓下一個玩家取得最後一席。舊訂單晚到只留下對帳紀錄。
        Registration expired = registrations.findById(firstHold.payment().getRegistrationId()).orElseThrow();
        expired.setPaymentExpiresAt(LocalDateTime.now(ZoneId.of("Asia/Taipei")).minusSeconds(1));
        reloadFromDatabase();
        assertEquals("EXPIRED", registrationService.findEventById(first.getId(), event.getId()).getStatus());
        var secondHold = registrationService.reserveForPayment(second.getId(), event.getId(), TEST_MERCHANT, 350);
        deliverTestPayment(firstHold.payment().getMerchantOrderNo(), 350, "TRADELATE", "SUCCESS");
        reloadFromDatabase();
        assertEquals("REVIEW_REQUIRED", payments.findByMerchantOrderNo(firstHold.payment().getMerchantOrderNo())
                .orElseThrow().getPaymentStatus());
        assertEquals(0, registrations.countByEventIdAndStatus(event.getId(), "REGISTERED"));
        deliverTestPayment(secondHold.payment().getMerchantOrderNo(), 350, "TRADEFAIL", "FAILURE");
        reloadFromDatabase();
        assertEquals("FAILED", payments.findByMerchantOrderNo(secondHold.payment().getMerchantOrderNo())
                .orElseThrow().getPaymentStatus());
        assertEquals("CANCELLED", registrationService.findEventById(second.getId(), event.getId()).getStatus());
    }

    @Test
    void verifiedPaymentConfirmsOnceAndCancellationRecordsFullRefund() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        Event event = createEvent(admin.getId(), 1);
        event.setRegistrationFee(1200);
        LocalDateTime deadline = LocalDateTime.now(ZoneId.of("Asia/Taipei")).plusMinutes(10).withNano(0);
        event.setRegistrationDeadline(deadline);
        reloadFromDatabase();
        var hold = registrationService.reserveForPayment(player.getId(), event.getId(), TEST_MERCHANT, 1200);
        assertEquals(deadline, hold.expiresAt());
        String orderNo = hold.payment().getMerchantOrderNo();
        assertThrows(IllegalArgumentException.class, () -> testGateway().handleNotify("00", "0".repeat(64)));

        // 先確認金額不符會被擋，再執行有效通知與重送。這段未呼叫藍新網路服務。
        assertThrows(IllegalArgumentException.class, () -> deliverTestPayment(orderNo, 1, "TRADEOK", "SUCCESS"));
        deliverTestPayment(orderNo, 1200, "TRADEOK", "SUCCESS");
        deliverTestPayment(orderNo, 1200, "TRADEOK", "SUCCESS");
        reloadFromDatabase();
        assertEquals(1, registrations.countByEventIdAndStatus(event.getId(), "REGISTERED"));
        registrationService.cancel(player.getId(), event.getId());
        reloadFromDatabase();
        assertEquals("REFUND_PENDING", payments.findByMerchantOrderNo(orderNo).orElseThrow().getPaymentStatus());
        paymentLifecycle.recordRefund(admin.getId(), event.getId(), hold.payment().getId(), "測試退款");
        reloadFromDatabase();
        assertEquals("REFUNDED", payments.findByMerchantOrderNo(orderNo).orElseThrow().getPaymentStatus());
    }

    private NewebPayService testGateway() {
        return new NewebPayService(registrationService, paymentLifecycle, TEST_MERCHANT, TEST_KEY,
                TEST_IV, "https://example.com");
    }

    private void deliverTestPayment(String orderNo, int amount, String tradeNo, String result) throws Exception {
        String plain = "Status=" + result + "&MerchantID=" + TEST_MERCHANT + "&Amt=" + amount
                + "&TradeNo=" + tradeNo + "&MerchantOrderNo=" + orderNo + "&RespondCode=00&PaymentType=CREDIT";
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(TEST_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new IvParameterSpec(TEST_IV.getBytes(StandardCharsets.UTF_8)));
        byte[] bytes = plain.getBytes(StandardCharsets.UTF_8);
        int padding = 32 - bytes.length % 32;
        byte[] padded = java.util.Arrays.copyOf(bytes, bytes.length + padding);
        java.util.Arrays.fill(padded, bytes.length, padded.length, (byte) padding);
        String info = HexFormat.of().formatHex(cipher.doFinal(padded));
        String input = "HashKey=" + TEST_KEY + "&" + info + "&HashIV=" + TEST_IV;
        String sha = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(StandardCharsets.UTF_8)));
        testGateway().handleNotify(info, sha);
    }

    private MockMvc mvc;
    private final List<Long> createdMemberIds = new ArrayList<>();
    private final List<Long> createdEventIds = new ArrayList<>();

    @AfterTransaction
    void verifyTestDataWasRolledBack() {
        // 在 Spring 回滾交易之後重新查詢，確認案例建立的資料沒有留在資料庫。
        for (Long memberId : createdMemberIds) {
            assertFalse(members.existsById(memberId), "測試會員應已回滾");
        }
        for (Long eventId : createdEventIds) {
            assertFalse(events.existsById(eventId), "測試活動應已回滾");
        }
    }

    @BeforeEach
    void prepare() {
        // 在建立案例資料前確認正在使用測試 schema，避免誤寫正式資料庫。
        String database = (String) entityManager.createNativeQuery("SELECT DATABASE()").getSingleResult();
        assertEquals("dnd_event_prod_test", database);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void cancellingAnEventQueuesOnlyCurrentRegistrations() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        Member attending = createMember();
        Member previouslyCancelled = createMember();
        Event event = createEvent(admin.getId(), 3);
        registrationService.register(attending.getId(), event.getId());
        registrationService.register(previouslyCancelled.getId(), event.getId());
        registrationService.cancel(previouslyCancelled.getId(), event.getId());
        reloadFromDatabase();

        mvc.perform(delete("/admin/events/" + event.getId()).with(adminSession))
                .andExpect(status().isOk());
        reloadFromDatabase();
        assertEquals("CANCELLED", events.findById(event.getId()).orElseThrow().getStatus());
        assertEquals(0L, registrations.countByEventIdAndStatus(event.getId(), "REGISTERED"));
        mvc.perform(delete("/admin/events/" + event.getId()).with(adminSession))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/events/" + event.getId() + "/notifications")
                .with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].memberId").value(attending.getId().intValue()))
                .andExpect(jsonPath("$[0].status").value("PENDING"));
    }

    @Test
    void eventPresentationSurvivesLegacyUpdatesAndAppearsOnPublicPages() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        Event legacyEvent = createEvent(admin.getId(), 2);
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei")).withNano(0);
        String body = """
                {
                    "title": "Presentation Integration Event",
                    "description": "Description",
                    "hostName": "Host",
                    "location": "Taipei",
                    "startAt": "%s",
                    "endAt": "%s",
                    "registrationDeadline": "%s",
                    "capacity": 2,
                    "beginnerFriendly": true%s
                }
                """.formatted(now.plusDays(2), now.plusDays(3), now.plusDays(1), "%s");

        mvc.perform(get("/events/" + legacyEvent.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverTheme").value("tavern"))
                .andExpect(jsonPath("$.tags.length()").value(0));

        String presentation = """
                , "coverTheme": "forest", "tags": [" 劇情向 ", "提供預製角色", "劇情向"]
                """;
        mvc.perform(post("/admin/events").with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(presentation)))
                .andExpect(status().isCreated());
        reloadFromDatabase();
        Event created = events.findAll(org.springframework.data.domain.Sort.by(
                org.springframework.data.domain.Sort.Direction.DESC, "id")).getFirst();
        createdEventIds.add(created.getId());

        mvc.perform(get("/events/" + created.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverTheme").value("forest"))
                .andExpect(jsonPath("$.tags[0]").value("劇情向"))
                .andExpect(jsonPath("$.tags[1]").value("提供預製角色"))
                .andExpect(jsonPath("$.tags.length()").value(2))
                .andExpect(jsonPath("$.beginnerFriendly").value(true));
        mvc.perform(get("/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].coverTheme", hasItem("forest")))
                .andExpect(jsonPath("$[*].tags[*]", hasItem("提供預製角色")));

        mvc.perform(put("/admin/events/" + created.getId()).with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted("")))
                .andExpect(status().isOk());
        reloadFromDatabase();
        mvc.perform(get("/admin/events/" + created.getId()).with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverTheme").value("forest"))
                .andExpect(jsonPath("$.tags.length()").value(2));

        String invalid = ", \"coverTheme\": \"unknown\", \"tags\": [\"12345678901234567\"]";
        mvc.perform(put("/admin/events/" + created.getId()).with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(invalid)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.coverTheme").exists());
        String tooMany = ", \"tags\": [\"1\",\"2\",\"3\",\"4\",\"5\",\"6\"]";
        mvc.perform(put("/admin/events/" + created.getId()).with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(tooMany)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.tags").exists());

        String clear = ", \"coverTheme\": \"castle\", \"tags\": []";
        mvc.perform(put("/admin/events/" + created.getId()).with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(body.formatted(clear)))
                .andExpect(status().isOk());
        reloadFromDatabase();
        mvc.perform(get("/events/" + created.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.coverTheme").value("castle"))
                .andExpect(jsonPath("$.tags.length()").value(0));
    }

    @Test
    void adminActivityPagesHaveStableOrderAndPreserveLegacyList() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        TokenResponse memberLogin = login(createMember());
        List<Long> ids = new ArrayList<>();
        for (int index = 0; index < 12; index++) {
            Event event = createEvent(admin.getId(), 2);
            if (index < 2) {
                event.setTitle("Admin search 100%_");
                if (index == 1) {
                    event.setStatus("CANCELLED");
                }
                events.saveAndFlush(event);
            }
            ids.add(event.getId());
        }
        reloadFromDatabase();

        mvc.perform(get("/admin/events/page").with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.events.length()").value(10))
                .andExpect(jsonPath("$.events[0].id").value(ids.get(11).intValue()))
                .andExpect(jsonPath("$.events[9].id").value(ids.get(2).intValue()));
        mvc.perform(get("/admin/events/page").param("page", "2")
                .with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.events[0].id").value(ids.get(1).intValue()))
                .andExpect(jsonPath("$.events[1].id").value(ids.get(0).intValue()));
        mvc.perform(get("/admin/events/page").param("keyword", "admin search 100%_")
                .with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(2));
        mvc.perform(get("/admin/events/page").param("keyword", "admin search 100%_")
                .param("editableOnly", "true").with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(1))
                .andExpect(jsonPath("$.events[0].id").value(ids.get(0).intValue()));
        mvc.perform(get("/admin/events/page").param("page", "0")
                .with(adminSession))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/events/page").header("Authorization", bearer(memberLogin)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/events").with(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void adminEventSearchUsesAllWordsAcrossFieldsAndKnownSpellings() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        String unique = "Admin" + UUID.randomUUID();
        Event mine = createEvent(admin.getId(), 2);
        mine.setTitle("失落的礦坑 蕃茄");
        mine.setHostName(unique);
        mine.setHiddenFromPublicList(true);
        Event cancelled = createEvent(admin.getId(), 2);
        cancelled.setTitle("失落的礦坑 蕃茄");
        cancelled.setHostName(unique);
        cancelled.setStatus("CANCELLED");
        reloadFromDatabase();
        mvc.perform(get("/admin/events/page").param("keyword", unique + " 礦坑　番茄 失落").with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(2));
        mvc.perform(get("/admin/events/page").param("keyword", unique + " 失落 礦坑")
                        .param("editableOnly", "true").with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(1))
                .andExpect(jsonPath("$.events[0].id").value(mine.getId().intValue()));
        mvc.perform(get("/admin/events/page").param("keyword", unique + " 不存在").with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(0));
        mvc.perform(get("/events/search-synonyms"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[2][0]").value("番茄"));
        mvc.perform(get("/events/page").param("q", unique + " 失落"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(0));
    }

    @Test
    void adminMemberSearchSplitsAcrossIdentityFieldsWithoutActivitySynonyms() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        String unique = "identity" + UUID.randomUUID();
        player.setAccount(unique);
        player.setName("番茄 桌遊");
        player.setEmail(unique + "@example.test");
        members.saveAndFlush(player);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(get("/admin/members").param("query", "番茄　" + unique.toUpperCase(java.util.Locale.ROOT))
                        .with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(player.getId().intValue()))
                .andExpect(jsonPath("$.items[0].password").doesNotExist());
        for (String word : List.of("蕃茄", "桌上遊戲", "不存在", "%", "_", "!")) {
            mvc.perform(get("/admin/members").param("query", unique + " " + word).with(adminSession))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
        }
        mvc.perform(get("/admin/members").param("query", "字".repeat(255)).with(adminSession))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/members").param("query", unique))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/members").param("query", unique)
                        .header("Authorization", bearer(login(player))))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicSearchSplitsWordsAndExpandsKnownSpellings() throws Exception {
        // 真實 MySQL 查詢整合測試，沿用類別的測試交易回滾；唯一文字避免混入其他測試資料。
        Member owner = createMember();
        String unique = "Search" + UUID.randomUUID();
        Event mine = createEvent(owner.getId(), 2);
        // 名稱與地點分別放不同詞，驗證 AND 條件可跨兩個搜尋欄位成立。
        mine.setTitle("失落的礦坑2 蕃茄 DND");
        mine.setLocation(unique + " 桌上遊戲");
        Event dragon = createEvent(owner.getId(), 2);
        dragon.setTitle("失落龍穴");
        dragon.setLocation(unique);
        Event hidden = createEvent(owner.getId(), 2);
        hidden.setTitle("失落的礦坑 蕃茄");
        hidden.setLocation(unique);
        hidden.setHiddenFromPublicList(true);
        reloadFromDatabase();

        mvc.perform(get("/events/page").param("q", unique + " 失落"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(2));
        // 半形／全形空白、詞序與同義寫法都應命中礦坑活動；隱藏的同名活動不可混入。
        for (String words : List.of("失落 礦坑", "礦坑　失落", "番茄", "蕃茄", "龍與地下城", "D&D", "桌遊")) {
            mvc.perform(get("/events/page").param("q", unique + " " + words))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(1))
                    .andExpect(jsonPath("$.events[0].id").value(mine.getId().intValue()));
        }
        // 尚未提供無空白中文斷詞，也不將任意同音字當成同義字。
        for (String words : List.of("失落礦坑", "失絡", "%", "_", "!", "失落 不存在")) {
            mvc.perform(get("/events/page").param("q", unique + " " + words))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(0));
        }
        // 經過實際 Controller → Service → ExceptionHandler，驗證長度超限回傳 HTTP 400。
        mvc.perform(get("/events/page").param("q", "字".repeat(101)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void publicSearchFiltersBeforePagingAndChecksActualAvailability() throws Exception {
        Member owner = createMember();
        String keyword = "Search_" + UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now(ZoneId.of("Asia/Taipei")).plusDays(2).withHour(23);
        Event lastMatch = null;
        for (int index = 0; index < 7; index++) {
            Event event = createEvent(owner.getId(), 1);
            event.setStartAt(start);
            event.setEndAt(start.plusHours(2));
            event.setRegistrationDeadline(start.minusHours(1));
            event.setLocation("北車 " + keyword);
            lastMatch = event;
        }
        Event full = createEvent(owner.getId(), 1);
        full.setTitle(keyword);
        registrations.saveAndFlush(new Registration(owner.getId(), full.getId()));
        Event closed = createEvent(owner.getId(), 1);
        closed.setTitle(keyword);
        closed.setRegistrationDeadline(LocalDateTime.now(ZoneId.of("Asia/Taipei")).minusHours(1));
        Event experienced = createEvent(owner.getId(), 1);
        experienced.setTitle(keyword);
        experienced.setBeginnerFriendly(false);
        Event differentDate = createEvent(owner.getId(), 1);
        differentDate.setTitle(keyword);
        differentDate.setStartAt(start.plusDays(1));
        differentDate.setEndAt(start.plusDays(1).plusHours(2));
        reloadFromDatabase();

        String date = start.toLocalDate().toString();
        mvc.perform(get("/events/page").param("q", "  " + keyword.toUpperCase(java.util.Locale.ROOT) + "  ")
                        .param("from", date).param("through", date)
                        .param("beginnerOnly", "true").param("availableOnly", "true").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalEvents").value(7))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.events[0].id").value(lastMatch.getId().intValue()))
                .andExpect(jsonPath("$.events[0].canRegister").value(true));
        mvc.perform(get("/events/page").param("q", keyword))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(11));
        mvc.perform(get("/events/page").param("q", keyword.replace("_", "%")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(0));
        mvc.perform(get("/events/page").param("from", date).param("through", start.minusDays(1).toLocalDate().toString()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void publicListsExcludeEndedAndHiddenEventsWhileKeepingDetailsAndRegistrations() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        String playerAuthorization = bearer(login(player));
        String keyword = "Visibility " + UUID.randomUUID();
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei"));

        Event upcoming = createEvent(admin.getId(), 2);
        upcoming.setTitle(keyword);
        registrations.saveAndFlush(new Registration(player.getId(), upcoming.getId()));
        Event ended = createEvent(admin.getId(), 2);
        ended.setTitle(keyword);
        ended.setRegistrationDeadline(now.minusHours(4));
        ended.setStartAt(now.minusHours(3));
        ended.setEndAt(now.minusHours(1));
        Event inProgress = createEvent(admin.getId(), 2);
        inProgress.setTitle(keyword);
        inProgress.setRegistrationDeadline(now.minusHours(2));
        inProgress.setStartAt(now.minusHours(1));
        inProgress.setEndAt(now.plusHours(1));
        reloadFromDatabase();

        mvc.perform(delete("/admin/events/" + inProgress.getId()).with(adminSession))
                .andExpect(status().isBadRequest());

        String path = "/admin/events/" + upcoming.getId();
        String visibility = path + "/list-visibility";
        mvc.perform(put(visibility).param("hidden", "true").header("Authorization", playerAuthorization))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(visibility).param("hidden", "true").with(adminSession))
                .andExpect(status().isOk());

        mvc.perform(get("/events/page").param("q", keyword))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(1))
                .andExpect(jsonPath("$.events[0].id").value(inProgress.getId().intValue()));
        mvc.perform(get("/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + ended.getId() + ")]").isEmpty())
                .andExpect(jsonPath("$[?(@.id == " + upcoming.getId() + ")]").isEmpty());
        mvc.perform(get("/events/" + ended.getId())).andExpect(status().isOk());
        mvc.perform(get("/events/" + upcoming.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.registeredCount").value(1));
        mvc.perform(get(path + "/notifications").with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(path).with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hiddenFromPublicList").value(true));
        mvc.perform(put(visibility).param("hidden", "false").with(adminSession))
                .andExpect(status().isOk());
        mvc.perform(get("/events/page").param("q", keyword))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalEvents").value(2));
    }

    @Test
    void publicActivityPagesKeepStableOrderAndExcludeCancelledEvents() throws Exception {
        Member owner = createMember();
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei"));
        List<Event> existingEvents = events.findByStatusAndHiddenFromPublicListFalseAndEndAtAfterOrderByStartAtAscIdAsc("OPEN", now);
        LocalDateTime start = LocalDateTime.now(ZoneId.of("Asia/Taipei")).plusDays(2);
        if (!existingEvents.isEmpty()) {
            start = existingEvents.get(0).getStartAt().minusDays(1);
        }

        List<Long> openIds = new ArrayList<>();
        for (int index = 0; index < 8; index++) {
            Event event = createEvent(owner.getId(), 2);
            event.setStartAt(start);
            LocalDateTime end = start.plusHours(4);
            if (end.isBefore(now.plusHours(1))) end = now.plusHours(1);
            event.setEndAt(end);
            event.setRegistrationDeadline(start.minusHours(1));
            if (index == 0) {
                event.setStatus("CANCELLED");
            } else {
                openIds.add(event.getId());
            }
        }
        reloadFromDatabase();

        mvc.perform(get("/events/page"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.totalEvents").value(existingEvents.size() + 7))
                .andExpect(jsonPath("$.events.length()").value(6))
                .andExpect(jsonPath("$.events[0].id").value(openIds.get(0).intValue()))
                .andExpect(jsonPath("$.events[5].id").value(openIds.get(5).intValue()));
        mvc.perform(get("/events/page").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events[0].id").value(openIds.get(6).intValue()));
        mvc.perform(get("/events/page").param("page", "0"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(existingEvents.size() + 7));
    }

    @Test
    void registrationCancellationAndReregistrationPersistThroughApi() throws Exception {
        Member member = createMember();
        TokenResponse login = login(member);
        Event event = createEvent(member.getId(), 2);

        mvc.perform(post("/registration").header("Authorization", bearer(login))
                .param("eventId", event.getId().toString()))
                .andExpect(status().isCreated());
        reloadFromDatabase();
        Optional<Registration> optionalOriginal =
                registrations.findByMemberIdAndEventId(member.getId(), event.getId());
        assertTrue(optionalOriginal.isPresent());
        Registration original = optionalOriginal.get();
        Long registrationId = original.getId();
        assertEquals("REGISTERED", original.getStatus());

        mvc.perform(delete("/registration/events/" + event.getId()).header("Authorization", bearer(login)))
                .andExpect(status().isOk());
        reloadFromDatabase();
        Optional<Registration> optionalCancelled = registrations.findById(registrationId);
        assertTrue(optionalCancelled.isPresent());
        Registration cancelled = optionalCancelled.get();
        assertEquals("CANCELLED", cancelled.getStatus());
        assertNotNull(cancelled.getCancelledAt());
        mvc.perform(get("/registration").header("Authorization", bearer(login)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$[0].canCancel").value(false));

        mvc.perform(post("/registration").header("Authorization", bearer(login))
                .param("eventId", event.getId().toString()))
                .andExpect(status().isCreated());
        reloadFromDatabase();
        Optional<Registration> optionalRestored =
                registrations.findByMemberIdAndEventId(member.getId(), event.getId());
        assertTrue(optionalRestored.isPresent());
        Registration restored = optionalRestored.get();
        assertEquals(registrationId, restored.getId());
        assertEquals("REGISTERED", restored.getStatus());
        assertNull(restored.getCancelledAt());
        assertEquals(1L, registrations.countByEventIdAndStatus(event.getId(), "REGISTERED"));
    }

    @Test
    void duplicateRegistrationAndFullCapacityKeepOriginalErrors() throws Exception {
        Member first = createMember();
        Member second = createMember();
        TokenResponse firstLogin = login(first);
        TokenResponse secondLogin = login(second);
        Event event = createEvent(first.getId(), 1);
        registrationService.register(first.getId(), event.getId());
        reloadFromDatabase();

        mvc.perform(post("/registration").header("Authorization", bearer(firstLogin))
                .param("eventId", event.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(ResponseMessages.getMessage(ResponseMessages.EVENT_REGISTERED_REPEAT)));
        mvc.perform(post("/registration").header("Authorization", bearer(secondLogin))
                .param("eventId", event.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(ResponseMessages.getMessage(ResponseMessages.EVENT_FULL)));
        assertEquals(1L, registrations.countByEventIdAndStatus(event.getId(), "REGISTERED"));
        assertTrue(registrations.findByMemberIdAndEventId(second.getId(), event.getId()).isEmpty());
    }

    @Test
    void deadlinePreventsRegistrationAndCancellation() throws Exception {
        Member member = createMember();
        TokenResponse login = login(member);
        Event event = createEvent(member.getId(), 2);
        event.setRegistrationDeadline(LocalDateTime.now(ZoneId.of("Asia/Taipei")).minusMinutes(1));
        Registration registration = registrations.saveAndFlush(new Registration(member.getId(), event.getId()));
        reloadFromDatabase();

        mvc.perform(get("/events/" + event.getId())).andExpect(status().isOk())
                .andExpect(jsonPath("$.canRegister").value(false));
        mvc.perform(post("/registration").header("Authorization", bearer(login))
                .param("eventId", event.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(ResponseMessages.getMessage(ResponseMessages.EVENT_REGISTRATION_DEADLINE_PASSED)));
        mvc.perform(delete("/registration/events/" + event.getId()).header("Authorization", bearer(login)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(ResponseMessages.getMessage(ResponseMessages.REGISTRATION_CANCELLATION_CLOSED)));
        reloadFromDatabase();
        Optional<Registration> stored = registrations.findById(registration.getId());
        assertTrue(stored.isPresent());
        assertEquals("REGISTERED", stored.get().getStatus());
    }

    @Test
    void historyPreservesOrderAndIncludesCancelledEvents() {
        Member member = createMember();
        Event open = createEvent(member.getId(), 2);
        Event cancelled = createEvent(member.getId(), 2);
        cancelled.setStatus("CANCELLED");
        Registration older = registrations.saveAndFlush(new Registration(member.getId(), open.getId()));
        older.setRegisteredAt(LocalDateTime.now(ZoneId.of("Asia/Taipei")).minusHours(2));
        Registration newer = registrations.saveAndFlush(new Registration(member.getId(), cancelled.getId()));
        newer.setStatus("CANCELLED");
        newer.setCancelledAt(LocalDateTime.now(ZoneId.of("Asia/Taipei")));
        reloadFromDatabase();

        List<RegistrationResponse> history = registrationService.findMyRegistrations(member.getId());

        assertEquals(2, history.size());
        assertEquals(cancelled.getId(), history.get(0).getEventId());
        assertEquals(cancelled.getTitle(), history.get(0).getEventTitle());
        assertEquals("CANCELLED", history.get(0).getEventStatus());
        assertFalse(history.get(0).isCanCancel());
        assertEquals(open.getId(), history.get(1).getEventId());
        assertTrue(history.get(1).isCanCancel());
    }

    @Test
    void profilePasswordAndLogoutChangesReachDatabase() throws Exception {
        Member member = createMember();
        TokenResponse login = login(member);
        MemberUpdateRequest profile = new MemberUpdateRequest();
        profile.setName("Updated Member");
        profile.setEmail("updated-" + UUID.randomUUID() + "@example.com");
        memberService.updateProfile(member.getId(), profile);
        MemberPasswordUpdateRequest password = new MemberPasswordUpdateRequest();
        password.setOldPassword(PASSWORD);
        password.setPassword("ChangedPassword123!");
        password.setConfirmPassword("ChangedPassword123!");
        memberService.updatePassword(member.getId(), password);
        reloadFromDatabase();

        Optional<Member> optionalStored = members.findById(member.getId());
        assertTrue(optionalStored.isPresent());
        Member stored = optionalStored.get();
        assertEquals(profile.getName(), stored.getName());
        assertEquals(profile.getEmail(), stored.getEmail());
        assertTrue(passwordEncoder.matches("ChangedPassword123!", stored.getPassword()));
        assertFalse(passwordEncoder.matches(PASSWORD, stored.getPassword()));
        mvc.perform(get("/members/me").header("Authorization", bearer(login)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Updated Member"))
                .andExpect(jsonPath("$.password").doesNotExist());

        mvc.perform(post("/members/logout").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", bearer(login))
                .content("{\"refreshToken\":\"" + login.getRefreshToken() + "\"}"))
                .andExpect(status().isOk());
        reloadFromDatabase();
        assertTrue(tokens.findActiveByAccessTokenHashAndOwnerType(
                jwtService.hashToken(login.getAccessToken()), AuthOwnerTypes.MEMBER).isEmpty());
        mvc.perform(get("/members/me").header("Authorization", bearer(login)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void disablingMemberPersistsRevocationOfAllTokens() {
        Member member = createMember();
        TokenResponse login = login(member);
        // 另外建立一筆登入紀錄，確認迴圈不只撤銷第一筆 Token。
        AuthToken additional = tokens.saveAndFlush(new AuthToken(AuthOwnerTypes.MEMBER, member.getId(),
                jwtService.hashToken("access-" + UUID.randomUUID()),
                jwtService.hashToken("refresh-" + UUID.randomUUID()),
                LocalDateTime.now().plusHours(1), LocalDateTime.now().plusDays(1)));
        reloadFromDatabase();

        memberService.disableMember(member.getId());
        reloadFromDatabase();

        Optional<Member> storedMember = members.findById(member.getId());
        assertTrue(storedMember.isPresent());
        assertEquals("DISABLED", storedMember.get().getStatus());
        assertTrue(tokens.findByOwnerTypeAndOwnerIdAndRevoked(AuthOwnerTypes.MEMBER, member.getId(), (byte) 0).isEmpty());
        Optional<AuthToken> storedToken = tokens.findById(additional.getId());
        assertTrue(storedToken.isPresent());
        assertEquals((byte) 1, storedToken.get().getRevoked());
        assertNotNull(storedToken.get().getDeletedAt());
        assertTrue(tokens.findActiveByRefreshTokenHashAndOwnerType(
                jwtService.hashToken(login.getRefreshToken()), AuthOwnerTypes.MEMBER).isEmpty());
    }

    @Test
    void expiredAccessTokenRotatesTokensAndRevokesOldRecord() throws Exception {
        Member member = createMember();
        LocalDateTime accessExpiry = LocalDateTime.now().minusMinutes(5);
        LocalDateTime refreshExpiry = LocalDateTime.now().plusDays(1);
        String access = jwtService.generateAccessToken(AuthOwnerTypes.MEMBER, member.getId(), accessExpiry);
        String refresh = jwtService.generateRefreshToken(AuthOwnerTypes.MEMBER, member.getId(), refreshExpiry);
        AuthToken old = tokens.saveAndFlush(new AuthToken(AuthOwnerTypes.MEMBER, member.getId(),
                jwtService.hashToken(access), jwtService.hashToken(refresh), accessExpiry, refreshExpiry));
        reloadFromDatabase();

        MvcResult result = mvc.perform(get("/members/me").header("Authorization", "Bearer " + access)
                .header("X-Refresh-Token", refresh))
                .andExpect(status().isOk()).andExpect(header().exists("X-New-Access-Token"))
                .andExpect(header().exists("X-New-Refresh-Token")).andReturn();
        String newAccess = result.getResponse().getHeader("X-New-Access-Token");
        String newRefresh = result.getResponse().getHeader("X-New-Refresh-Token");
        reloadFromDatabase();
        Optional<AuthToken> storedOldToken = tokens.findById(old.getId());
        assertTrue(storedOldToken.isPresent());
        assertEquals((byte) 1, storedOldToken.get().getRevoked());
        assertNotNull(storedOldToken.get().getDeletedAt());
        assertNotEquals(access, newAccess);
        assertNotEquals(refresh, newRefresh);
        assertTrue(tokens.findActiveByAccessTokenHashAndOwnerType(
                jwtService.hashToken(newAccess), AuthOwnerTypes.MEMBER).isPresent());
        mvc.perform(get("/members/me").header("Authorization", "Bearer " + newAccess))
                .andExpect(status().isOk());
        mvc.perform(get("/members/me").header("Authorization", "Bearer " + access)
                .header("X-Refresh-Token", refresh)).andExpect(status().isUnauthorized());
    }

    @Test
    void authenticationAndOwnershipChecksRejectInvalidRequests() throws Exception {
        Member member = createMember();
        Member other = createMember();
        TokenResponse login = login(member);
        mvc.perform(get("/members/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/members/me").header("Authorization", "Bearer invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/members/" + other.getId()).header("Authorization", bearer(login)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/members/logout").header("Authorization", bearer(login))
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"missing\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errors.refreshToken").value(ResponseMessages.getMessage(ResponseMessages.TOKEN_INVALID)));
    }

    @Test
    void validationAndMissingResourcesUseOriginalHttpResponses() throws Exception {
        mvc.perform(post("/members").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.account").exists())
                .andExpect(jsonPath("$.errors.password").exists());
        mvc.perform(get("/events/" + Long.MAX_VALUE)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(ResponseMessages.getMessage(ResponseMessages.EVENT_NOT_FOUND)));
        mvc.perform(post("/members/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"missing-" + UUID.randomUUID() + "\",\"password\":\"password\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.account").value(ResponseMessages.getMessage(ResponseMessages.MEMBER_LOGIN_FAILED)));
    }

    private Member createMember() {
        // 每個案例使用獨立帳號，不依賴既有 seed 或固定 ID。
        String suffix = UUID.randomUUID().toString().replace("-", "");
        MemberRegisterRequest request = new MemberRegisterRequest();
        request.setAccount("it_" + suffix.substring(0, 16));
        request.setName("Integration Member");
        request.setEmail("it_" + suffix + "@example.com");
        request.setPassword(PASSWORD);
        request.setConfirmPassword(PASSWORD);
        memberService.register(request);
        Optional<Member> member = members.findByAccountAndStatus(request.getAccount(), "ACTIVE");
        assertTrue(member.isPresent());
        createdMemberIds.add(member.get().getId());
        return member.get();
    }

    private TokenResponse login(Member member) {
        MemberLoginRequest request = new MemberLoginRequest();
        request.setAccount(member.getAccount());
        request.setPassword(PASSWORD);
        return memberService.login(request);
    }

    private Event createEvent(Long ownerId, int capacity) {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei"));
        Event event = new Event("Integration Event " + UUID.randomUUID(), "Description", "Host", "Taipei",
                now.plusDays(2), now.plusDays(3), now.plusDays(1), capacity, true, ownerId);
        Event saved = events.saveAndFlush(event);
        createdEventIds.add(saved.getId());
        return saved;
    }

    private String bearer(TokenResponse login) {
        return "Bearer " + login.getAccessToken();
    }

    @Test
    void registrationRejectsOverlappingEventsAtTheSameVenue() {
        Member member = createMember();
        Event first = createEvent(member.getId(), 2);
        Event adjacent = createEvent(member.getId(), 2);
        Event overlapping = createEvent(member.getId(), 2);
        adjacent.setStartAt(first.getEndAt());
        adjacent.setEndAt(first.getEndAt().plusHours(2));
        overlapping.setStartAt(first.getEndAt().minusMinutes(30));
        overlapping.setEndAt(first.getEndAt().plusHours(1));
        reloadFromDatabase();

        registrationService.register(member.getId(), first.getId());
        registrationService.register(member.getId(), adjacent.getId());

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> registrationService.register(member.getId(), overlapping.getId()));
        assertEquals("你已報名另一場時段重疊的活動", error.getMessage());
        assertEquals(0, registrations.countByEventIdAndStatus(overlapping.getId(), "REGISTERED"));
    }


    @Test
    void remindersUsePrimaryAndLateWindowsAndSendOnlyOnce() {
        Member owner = createMember();
        Member early = createMember();
        Member late = createMember();
        Member tooLate = createMember();
        Member cancelled = createMember();
        Event event = createEvent(owner.getId(), 5);
        LocalDateTime start = LocalDateTime.of(2099, 1, 10, 14, 0);
        event.setStartAt(start);
        event.setEndAt(start.plusHours(4));
        event.setRegistrationDeadline(start.minusHours(2));
        event.setLocation("Taipei & Table 2");
        LocalDateTime primary = start.minusHours(24);
        LocalDateTime fallback = start.minusHours(4);
        saveReminderRegistration(early, event, primary.minusMinutes(1), false);
        saveReminderRegistration(late, event, primary.plusMinutes(1), false);
        saveReminderRegistration(tooLate, event, fallback, false);
        saveReminderRegistration(cancelled, event, primary.minusMinutes(1), true);
        reloadFromDatabase();

        var sender = org.mockito.Mockito.mock(CancellationNotificationDelivery.class,
                invocation -> { throw new IllegalStateException("Simulated ambiguous delivery"); });
        var delivery = new EventReminderDelivery(jdbc, members, sender, false, "https://example.com/");
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(delivery, "deliverDue", primary);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(delivery, "deliverDue", fallback);
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(delivery, "deliverDue", fallback.plusMinutes(1));

        var invocations = org.mockito.Mockito.mockingDetails(sender).getInvocations();
        assertEquals(2, invocations.size());
        var calls = new ArrayList<>(invocations);
        assertEquals(early.getId(), ((Member) calls.get(0).getArgument(0)).getId());
        assertEquals(late.getId(), ((Member) calls.get(1).getArgument(0)).getId());
        String message = calls.get(1).getArgument(2);
        assertTrue(message.contains("Taipei+%26+Table+2"));
        assertTrue(message.contains("https://example.com/my-registrations.html"));
    }

    private void saveReminderRegistration(Member member, Event event, LocalDateTime time, boolean cancelled) {
        Registration registration = registrations.saveAndFlush(new Registration(member.getId(), event.getId()));
        registration.setRegisteredAt(time);
        if (cancelled) {
            registration.setStatus("CANCELLED");
            registration.setCancelledAt(time.plusMinutes(1));
        }
        registrations.save(registration);
    }


    @Test
    void adminSuspensionBlocksNewRegistrationWithoutBlockingCancellation() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        String playerAuth = bearer(login(player));
        Event existing = createEvent(admin.getId(), 2);
        Event another = createEvent(admin.getId(), 2);
        registrationService.register(player.getId(), existing.getId());
        String path = "/admin/members/" + player.getId();
        String suspend = "{\"action\":\"SUSPEND\",\"reason\":\"測試\"}";

        mvc.perform(get("/admin/members").header("Authorization", playerAuth))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/members").param("query", player.getEmail()).with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(player.getId()));
        mvc.perform(post(path + "/suspension").with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content(suspend))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.member.suspended").value(true))
                .andExpect(jsonPath("$.member.password").doesNotExist())
                .andExpect(jsonPath("$.actions[0].reason").value("測試"))
                .andExpect(jsonPath("$.registrations[0].status").value("REGISTERED"));
        mvc.perform(post("/registration").param("eventId", another.getId().toString())
                .header("Authorization", playerAuth))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("帳號停權中，無法報名新活動"));
        mvc.perform(delete("/registration/events/" + existing.getId()).header("Authorization", playerAuth))
                .andExpect(status().isOk());
        mvc.perform(post(path + "/suspension").with(adminSession)
                .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"LIFT\",\"reason\":\"解除測試\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(adminSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.member.suspended").value(false));
        mvc.perform(post("/registration").param("eventId", another.getId().toString())
                .header("Authorization", playerAuth)).andExpect(status().isCreated());
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei"));
        player.setSuspendedAt(now.minusDays(1));
        player.setSuspendedUntil(now);
        assertFalse(player.isSuspendedAt(now));
        assertTrue(player.isSuspendedAt(now.minusSeconds(1)));
    }

    @Test
    void adminAndMemberLoginStatesRemainIndependent() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        TokenResponse memberLogin = login(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        // 同一帳號從會員入口登入，仍不能只靠會員 Token 進入後台。
        mvc.perform(get("/admin/events").header("Authorization", bearer(memberLogin)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/members/me").with(adminSession)).andExpect(status().isUnauthorized());
        mvc.perform(get("/members/me").header("Authorization", bearer(memberLogin)))
                .andExpect(status().isOk());
        mvc.perform(get("/admin-events.html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/admin-events.html").with(adminSession)).andExpect(status().isOk());
        mvc.perform(post("/admin/auth/logout").with(adminSession)).andExpect(status().isOk());
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isUnauthorized());
        // 後台登出不會清除或撤銷會員登入。
        mvc.perform(get("/members/me").header("Authorization", bearer(memberLogin)))
                .andExpect(status().isOk());
    }

    @Test
    void frontLogoutThenOrdinaryMemberLoginCannotReuseAdminSession() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isOk());
        // 即使沒有會員 JWT，前台登出也必須撤銷後台 Session。
        mvc.perform(post("/members/logout-session").with(adminSession).header("X-Session-Logout", "1"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isUnauthorized());
        mvc.perform(post("/members/login").with(adminSession).contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"" + player.getAccount() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin-events.html").with(adminSession)).andExpect(status().is3xxRedirection());
    }

    @Test
    void switchingMemberAccountEvenWithoutLogoutRevokesPreviousAdmin() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member player = createMember();
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(post("/members/login").with(adminSession).contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"" + player.getAccount() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/members").with(adminSession)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/admin/events/1").with(adminSession)).andExpect(status().isUnauthorized());
        // 同一管理員改走會員入口，也不能繼承先前後台權限。
        AdminTestSession nextSession = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(post("/members/login").with(nextSession).contentType(MediaType.APPLICATION_JSON)
                .content("{\"account\":\"" + admin.getAccount() + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/events").with(nextSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void memberLogoutApiRevokesAdminAndLogoutSessionRequiresHeader() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        TokenResponse memberLogin = login(admin);
        AdminTestSession adminSession = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(post("/members/logout-session").with(adminSession)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isOk());
        mvc.perform(post("/members/logout").with(adminSession).header("Authorization", bearer(memberLogin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + memberLogin.getRefreshToken() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/admin/events").with(adminSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void adminUsesOwnMemberFeaturesWithoutReloginOrLosingAdminSession() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        Member other = createMember();
        AdminTestSession session = new AdminTestSession(mvc, admin, PASSWORD);
        mvc.perform(get("/members/me").with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(admin.getId()));
        mvc.perform(get("/registration").with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
        // 使用與免費報名前台相同的查詢參數，確認 Session 身分與 CSRF 都有生效。
        Event freeEvent = createEvent(other.getId(), 2);
        freeEvent.setRegistrationFee(0);
        reloadFromDatabase();
        String registrationUrl = "/registration?eventId=" + freeEvent.getId();
        mvc.perform(post(registrationUrl).with(session).header("X-Admin-Front", "1")
                .with(request -> { request.removeHeader("X-Admin-CSRF"); return request; }))
                .andExpect(status().isForbidden());
        assertEquals(0L, registrations.countByEventIdAndStatus(freeEvent.getId(), "REGISTERED"));
        mvc.perform(post(registrationUrl).with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isCreated());
        reloadFromDatabase();
        assertEquals("REGISTERED", registrations.findByMemberIdAndEventId(admin.getId(), freeEvent.getId()).get().getStatus());
        assertTrue(registrations.findByMemberIdAndEventId(other.getId(), freeEvent.getId()).isEmpty());
        mvc.perform(get("/registration/events/" + freeEvent.getId()).with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REGISTERED"));
        mvc.perform(delete("/registration/events/" + freeEvent.getId()).with(session).header("X-Admin-Front", "1")
                .with(request -> { request.removeHeader("X-Admin-CSRF"); return request; }))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/registration/events/" + freeEvent.getId()).with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isOk());
        reloadFromDatabase();
        assertEquals("CANCELLED", registrations.findByMemberIdAndEventId(admin.getId(), freeEvent.getId()).get().getStatus());
        assertEquals(0L, registrations.countByEventIdAndStatus(freeEvent.getId(), "REGISTERED"));
        String profile = "/members/" + admin.getId() + "/profile";
        mvc.perform(put(profile).with(session).header("X-Admin-Front", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"管理員前台測試\",\"email\":\"" + admin.getEmail() + "\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/members/me").with(session).header("X-Admin-Front", "1"))
                .andExpect(jsonPath("$.name").value("管理員前台測試"));
        mvc.perform(get("/admin/events").with(session)).andExpect(status().isOk());
        // 前台僅能操作自己，ADMIN 資料庫角色不代表能改別人的會員資料。
        mvc.perform(get("/members/" + other.getId()).with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(profile).with(session).header("X-Admin-Front", "1")
                .with(request -> { request.removeHeader("X-Admin-CSRF"); return request; })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"不能儲存\",\"email\":\"" + admin.getEmail() + "\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/members/logout-session").with(session).header("X-Session-Logout", "1"))
                .andExpect(status().isOk());
        mvc.perform(get("/members/me").with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/events").with(session)).andExpect(status().isUnauthorized());
    }

    // 真實 API 與 MySQL 驗證：不經過前端也必須遵守同一組欄位限制。
    @Test
    void createAndUpdateRejectInvalidEventFieldsWithoutSaving() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession session = new AdminTestSession(mvc, admin, PASSWORD);
        Event target = createEvent(admin.getId(), 2);
        String originalTitle = target.getTitle();
        long originalCount = events.count();
        Object[][] invalidValues = {
            {"title", " ", "活動名稱不能空白"},
            {"title", "名".repeat(101), "活動名稱最多 100 字元"},
            {"title", "活動\n名稱", "活動名稱不能包含換行"},
            {"description", " ", "活動介紹不能空白"},
            {"description", "文".repeat(5001), "活動介紹最多 5000 字元"},
            {"hostName", "人".repeat(51), "主持人名稱最多 50 字元"},
            {"location", "址".repeat(256), "地點最多 255 字元"},
            {"capacity", 0, "名額上限必須是 1～50 人的整數"},
            {"capacity", 51, "名額上限必須是 1～50 人的整數"},
            {"capacity", null, "名額上限不能空白"},
            {"tags", List.of("a", "b", "c", "d", "e", "f"), "最多可填寫 5 個自訂標籤"},
            {"tags", List.of("字".repeat(17)), "每個自訂標籤最多 16 字元"},
            {"tags", List.of(" "), "自訂標籤不能空白"},
            {"tags", List.of("一\n二"), "自訂標籤不能包含換行"},
            {"coverTheme", "invalid", "請選擇有效的預設封面"}
        };
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        for (Object[] invalid : invalidValues) {
            String field = (String) invalid[0];
            var payload = validEventPayload();
            payload.put(field, invalid[1]);
            String errorField = field;
            if ("tags".equals(field) && ((List<?>) invalid[1]).size() == 1) errorField = "tags[0]";
            for (boolean update : new boolean[] {false, true}) {
                var request = update ? put("/admin/events/" + target.getId()) : post("/admin/events");
                mvc.perform(request.with(session).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(payload)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.errors['" + errorField + "']").value(invalid[2]));
            }
        }
        // JSON 小數不得被自動截斷成整數；錯誤日期也必須回傳 400。
        for (Object[] invalid : new Object[][] {{"capacity", 1.5}, {"startAt", "2028-02-30T12:00:00"}, {"startAt", "not-a-date"}}) {
            var payload = validEventPayload();
            payload.put((String) invalid[0], invalid[1]);
            for (boolean update : new boolean[] {false, true}) {
                var request = update ? put("/admin/events/" + target.getId()) : post("/admin/events");
                mvc.perform(request.with(session).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(payload))).andExpect(status().isBadRequest());
            }
        }
        reloadFromDatabase();
        assertEquals(originalCount, events.count());
        assertEquals(originalTitle, events.findById(target.getId()).get().getTitle());
        assertEquals(2, events.findById(target.getId()).get().getCapacity());
    }

    @Test
    void createAndUpdateAcceptMaximumEventLengthsAndBothCapacityBoundaries() throws Exception {
        Member admin = createMember();
        admin.setRole("ADMIN");
        members.saveAndFlush(admin);
        AdminTestSession session = new AdminTestSession(mvc, admin, PASSWORD);
        Event target = createEvent(admin.getId(), 2);
        var payload = validEventPayload();
        payload.put("title", "名".repeat(100));
        payload.put("description", "文".repeat(5000));
        payload.put("hostName", "人".repeat(50));
        payload.put("location", "址".repeat(255));
        payload.put("tags", List.of("一".repeat(16), "二".repeat(16), "三".repeat(16), "四".repeat(16), "五".repeat(16)));
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        long count = events.count();
        for (int capacity : new int[] {1, 50}) {
            payload.put("capacity", capacity);
            mvc.perform(post("/admin/events").with(session).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(payload))).andExpect(status().isCreated());
            mvc.perform(put("/admin/events/" + target.getId()).with(session).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(payload))).andExpect(status().isOk());
            reloadFromDatabase();
            Event saved = events.findById(target.getId()).get();
            assertEquals(capacity, saved.getCapacity());
            assertEquals(5000, saved.getDescription().length());
            assertEquals(84, saved.getCustomTags().length());
        }
        assertEquals(count + 2, events.count());
    }

    private java.util.Map<String, Object> validEventPayload() {
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Taipei")).withNano(0);
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("title", "Validation Event");
        body.put("description", "Description");
        body.put("hostName", "Host");
        body.put("location", "Taipei");
        body.put("startAt", now.plusDays(3).toString());
        body.put("endAt", now.plusDays(4).toString());
        body.put("registrationDeadline", now.plusDays(2).toString());
        body.put("capacity", 2);
        body.put("beginnerFriendly", true);
        body.put("coverTheme", "tavern");
        body.put("tags", List.of("新手"));
        return body;
    }

    @Test
    void passwordApisRejectInvalidNewLengthsButLegacyPasswordsStillLogin() throws Exception {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        // 每種舊密碼使用獨立會員，分別驗證會員與管理員登入入口。
        for (String legacy : new String[] {"old123", "x".repeat(40)}) {
            Member member = createMember();
            member.setRole("ADMIN");
            member.setPassword(passwordEncoder.encode(legacy));
            reloadFromDatabase();
            member = members.findById(member.getId()).get();
            mvc.perform(post("/members/login").contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(java.util.Map.of("account", member.getAccount(), "password", legacy))))
                    .andExpect(status().isOk());
            AdminTestSession session = new AdminTestSession(mvc, member, legacy);
            for (int length : new int[] {14, 31}) {
                String password = "a".repeat(length);
                var body = new java.util.LinkedHashMap<String, Object>();
                body.put("password", password);
                body.put("confirmPassword", password);
                body.put("oldPassword", legacy);
                mvc.perform(put("/members/" + member.getId() + "/password").with(session).header("X-Admin-Front", "1")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.errors.password").value("新密碼長度必須是 15 到 30 個字元"));
                body.put("token", "not-consumed");
                mvc.perform(post("/members/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body))).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.errors.password").value("新密碼長度必須是 15 到 30 個字元"));
                body.put("account", "new-validation-account");
                body.put("name", "Tester");
                body.put("email", "validation@example.com");
                mvc.perform(post("/members").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(body))).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.errors.password").value("新密碼長度必須是 15 到 30 個字元"));
            }
            reloadFromDatabase();
            member = members.findById(member.getId()).get();
            assertTrue(passwordEncoder.matches(legacy, member.getPassword()));
        }
    }

    @Test
    void repeatedMemberLoginPersistsDistinctTokensAndLogoutOnlyRevokesItsOwnLogin() throws Exception {
        Member member = createMember();
        String[] accessTokens = new String[3];
        String[] refreshTokens = new String[3];
        java.util.Set<String> identifiers = new java.util.HashSet<>();
        String loginBody = "{\"account\":\"" + member.getAccount() + "\",\"password\":\"" + PASSWORD + "\"}";
        for (int index = 0; index < accessTokens.length; index++) {
            MvcResult result = mvc.perform(post("/members/login").contentType(MediaType.APPLICATION_JSON)
                    .content(loginBody)).andExpect(status().isOk()).andReturn();
            String json = result.getResponse().getContentAsString();
            accessTokens[index] = com.jayway.jsonpath.JsonPath.read(json, "$.accessToken");
            refreshTokens[index] = com.jayway.jsonpath.JsonPath.read(json, "$.refreshToken");
            assertTrue(identifiers.add(jwtService.parse(accessTokens[index]).getId()));
            assertTrue(identifiers.add(jwtService.parse(refreshTokens[index]).getId()));
            reloadFromDatabase();
            assertTrue(tokens.findActiveByAccessTokenHashAndOwnerType(
                    jwtService.hashToken(accessTokens[index]), AuthOwnerTypes.MEMBER).isPresent());
        }
        assertEquals(6, identifiers.size());
        assertEquals(3, tokens.findByOwnerTypeAndOwnerIdAndRevoked(AuthOwnerTypes.MEMBER, member.getId(), (byte) 0).size());
        mvc.perform(post("/members/logout").header("Authorization", "Bearer " + accessTokens[0])
                .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"" + refreshTokens[0] + "\"}"))
                .andExpect(status().isOk());
        reloadFromDatabase();
        mvc.perform(get("/members/me").header("Authorization", "Bearer " + accessTokens[0]))
                .andExpect(status().isUnauthorized());
        for (int index = 1; index < accessTokens.length; index++) {
            mvc.perform(get("/members/me").header("Authorization", "Bearer " + accessTokens[index]))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(member.getId()));
        }
    }

    @Test
    void registrationApiEnforcesNewAccountAndNameRules() throws Exception {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("name", "玩家");
        body.put("account", "player_1");
        body.put("email", "member-fields-" + UUID.randomUUID() + "@example.com");
        body.put("password", PASSWORD);
        body.put("confirmPassword", PASSWORD);
        long count = members.count();
        for (String invalid : new String[] {"abc", "a".repeat(21), "玩家1234", "test@site", "has space", "test/name", "test+name"}) {
            body.put("account", invalid);
            mvc.perform(post("/members").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.account").isString());
        }
        body.put("account", "name-test");
        body.put("name", "名".repeat(31));
        mvc.perform(post("/members").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.name").value("姓名或暱稱最多 30 字元"));
        assertEquals(count, members.count());
        // 4 與 20 字元邊界，以及新允許的全部符號，都要能透過真正 API 建立。
        for (String account : new String[] {"a.-_", "a".repeat(20)}) {
            body.put("account", account);
            body.put("name", "名".repeat(30));
            body.put("email", "member-fields-" + UUID.randomUUID() + "@example.com");
            mvc.perform(post("/members").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                    .andExpect(status().isCreated());
            reloadFromDatabase();
            Optional<Member> saved = members.findByAccountAndStatus(account, "ACTIVE");
            assertTrue(saved.isPresent());
            createdMemberIds.add(saved.get().getId());
            assertEquals(30, saved.get().getName().length());
        }
        assertEquals(count + 2, members.count());
    }

    @Test
    void legacyAccountsStillLoginAndProfileUpdatesUseNewNameLimit() throws Exception {
        Member member = createMember();
        String legacyAccount = "legacy@" + UUID.randomUUID();
        member.setAccount(legacyAccount);
        member.setName("舊".repeat(40));
        member.setRole("ADMIN");
        reloadFromDatabase();
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        mvc.perform(post("/members/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("account", legacyAccount, "password", PASSWORD))))
                .andExpect(status().isOk());
        AdminTestSession session = new AdminTestSession(mvc, member, PASSWORD);
        mvc.perform(get("/members/me").with(session).header("X-Admin-Front", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("舊".repeat(40)));
        for (String invalid : new String[] {" ", "名".repeat(31)}) {
            mvc.perform(put("/members/" + member.getId() + "/profile").with(session).header("X-Admin-Front", "1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(java.util.Map.of("name", invalid, "email", member.getEmail()))))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.name").isString());
        }
        mvc.perform(put("/members/" + member.getId() + "/profile").with(session).header("X-Admin-Front", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(java.util.Map.of("name", "名".repeat(30), "email", member.getEmail()))))
                .andExpect(status().isOk());
        reloadFromDatabase();
        Member saved = members.findById(member.getId()).get();
        assertEquals(legacyAccount, saved.getAccount());
        assertEquals(30, saved.getName().length());
    }

    @Test
    void eventPublicFieldsRejectSensitiveContentWithNoMatchDetails() throws Exception {
        Member admin=createMember(); admin.setRole("ADMIN"); members.saveAndFlush(admin);
        AdminTestSession session=new AdminTestSession(mvc,admin,PASSWORD);
        Event target=createEvent(admin.getId(),2);
        String original=target.getTitle(); long count=events.count();
        var mapper=tools.jackson.databind.json.JsonMapper.builder().build();
        for(String field:new String[]{"title","description","hostName","location","tags"}) {
            var body=validEventPayload();
            if("tags".equals(field)) body.put(field,List.of("操你媽"));
            else body.put(field,"前文操你媽後文");
            for(boolean update:new boolean[]{false,true}) {
                var request=update?put("/admin/events/"+target.getId()):post("/admin/events");
                mvc.perform(request.with(session).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("內容不符合發布規範，請調整後再試。"))
                    .andExpect(jsonPath("$.errors").doesNotExist());
            }
        }
        reloadFromDatabase();
        assertEquals(count,events.count()); assertEquals(original,events.findById(target.getId()).get().getTitle());
    }

    @Test
    void onlyAdminSessionCanReadModerationHealthWithoutExposingCredentials() throws Exception {
        mvc.perform(get("/admin/moderation/status")).andExpect(status().isUnauthorized());
        Member admin = createMember(); admin.setRole("ADMIN"); members.saveAndFlush(admin);
        TokenResponse memberLogin = login(admin);
        mvc.perform(get("/admin/moderation/status").header("Authorization",bearer(memberLogin)))
                .andExpect(status().isUnauthorized());
        AdminTestSession session = new AdminTestSession(mvc,admin,PASSWORD);
        mvc.perform(get("/admin/moderation/status").with(session)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control","no-store"))
                .andExpect(jsonPath("$.state").value("DISABLED"))
                .andExpect(jsonPath("$.apiKey").doesNotExist());
    }

    private void reloadFromDatabase() {
        // flush 將變更送到 MySQL；clear 清除 JPA 快取，後續查詢才會重新讀取資料庫。
        // 這不會提交交易，案例結束後仍會回滾。
        entityManager.flush();
        entityManager.clear();
    }
}
