package student.jia.my_project_spring_boot_261021.repository;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import student.jia.my_project_spring_boot_261021.entity.Event;

// 自訂 Repository：詞數不固定，所以逐步組合查詢；使用參數綁定，不拼接使用者文字。
public class PublicEventSearchRepositoryImpl implements PublicEventSearchRepository {
    // Spring 注入 EntityManager，供這個自訂實作用 JPQL 查詢 Entity。
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Page<Event> searchPublic(List<List<String>> keywordGroups, LocalDateTime from, LocalDateTime until,
            boolean beginnerOnly, boolean availableOnly, boolean paymentsReady,
            LocalDateTime now, Pageable pageable) {
        // 先保留公開列表的共同限制，再加入數量不固定的關鍵字條件。
        // 此處是 JPQL：Event、Registration 與屬性名稱對應 Java Entity，不是直接寫資料表名稱。
        // availableOnly 為 true 時，檢查金流可用性、報名截止時間與剩餘名額。
        // 計算名額包含 REGISTERED，以及尚未過期的 PENDING_PAYMENT，避免忽略付款保留。
        StringBuilder conditions = new StringBuilder("""
                FROM Event e
            WHERE e.status = 'OPEN'
              AND e.hiddenFromPublicList = false
              AND e.endAt > :now
              AND (:startFrom IS NULL OR e.startAt >= :startFrom)
              AND (:until IS NULL OR e.startAt < :until)
              AND (:beginnerOnly = false OR e.beginnerFriendly = true)
              AND (:availableOnly = false OR (
                  (e.registrationFee = 0 OR :paymentsReady = true)
                  AND e.registrationDeadline > :now
                  AND e.capacity > (SELECT COUNT(r) FROM Registration r
                       WHERE r.eventId = e.id AND (r.status = 'REGISTERED'
                           OR (r.status = 'PENDING_PAYMENT' AND r.paymentExpiresAt > :now)))
              ))
                """);
        // 查詢中的 :startFrom 等是具名參數；Map 保存名稱與實際值，稍後綁定到兩支查詢。
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("startFrom", from);
        parameters.put("until", until);
        parameters.put("beginnerOnly", beginnerOnly);
        parameters.put("availableOnly", availableOnly);
        parameters.put("paymentsReady", paymentsReady);
        parameters.put("now", now);

        // 公開活動只搜尋名稱與地點，維持原有可搜尋欄位。
        KeywordSearchConditions.append(conditions, parameters, keywordGroups, List.of("e.title", "e.location"));

        // 相同 conditions 分別查當頁資料及總筆數，確保篩選先於分頁。
        // 開始時間相同時用 ID 排序，讓換頁結果穩定；TypedQuery 的型別表示查詢回傳的內容。
        TypedQuery<Event> results = entityManager.createQuery(
                "SELECT e " + conditions + " ORDER BY e.startAt ASC, e.id ASC", Event.class);
        TypedQuery<Long> count = entityManager.createQuery("SELECT COUNT(e) " + conditions, Long.class);
        // 每個參數都要綁定兩次：資料查詢與計數查詢各自持有參數值。
        for (Map.Entry<String, Object> parameter : parameters.entrySet()) {
            results.setParameter(parameter.getKey(), parameter.getValue());
            count.setParameter(parameter.getKey(), parameter.getValue());
        }
        // offset 是要略過幾筆，例如每頁 6 筆的第 2 頁略過 6 筆；Service 已檢查頁碼範圍。
        // 計數查詢不分頁；PageImpl 把當頁清單、分頁設定與總筆數包成 Page<Event> 回傳。
        results.setFirstResult((int) pageable.getOffset());
        results.setMaxResults(pageable.getPageSize());
        return new PageImpl<>(results.getResultList(), pageable, count.getSingleResult());
    }
    @Override
    public Page<Event> searchAdmin(List<List<String>> groups, boolean editableOnly,
            LocalDateTime now, Pageable pageable) {
        // 管理員權限由 Service 先驗證；保留可編輯活動限制，並額外搜尋主持人。
        StringBuilder conditions = new StringBuilder("""
                FROM Event e WHERE (:editableOnly = false OR (e.status = 'OPEN' AND e.startAt > :now))
                """);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("editableOnly", editableOnly);
        parameters.put("now", now);
        KeywordSearchConditions.append(conditions, parameters, groups,
                List.of("e.title", "e.location", "e.hostName"));
        TypedQuery<Event> results = entityManager.createQuery(
                "SELECT e " + conditions + " ORDER BY e.createdAt DESC, e.id DESC", Event.class);
        TypedQuery<Long> count = entityManager.createQuery("SELECT COUNT(e) " + conditions, Long.class);
        for (Map.Entry<String, Object> parameter : parameters.entrySet()) {
            results.setParameter(parameter.getKey(), parameter.getValue());
            count.setParameter(parameter.getKey(), parameter.getValue());
        }
        results.setFirstResult((int) pageable.getOffset());
        results.setMaxResults(pageable.getPageSize());
        return new PageImpl<>(results.getResultList(), pageable, count.getSingleResult());
    }

}
