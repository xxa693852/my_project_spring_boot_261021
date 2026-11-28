package student.jia.my_project_spring_boot_261021.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import student.jia.my_project_spring_boot_261021.entity.Event;

/**
 * EventRepository 繼承的自訂查詢介面；實作放在 PublicEventSearchRepositoryImpl。
 * 詞組數量不固定，由實作逐步組合條件，不需要在介面列出固定數量的關鍵字參數。
 */
public interface PublicEventSearchRepository {
    /**
     * keywordGroups 為 EventSearchTerms 整理後的詞組；不同組 AND，同組寫法 OR。
     * from 為包含的起始時間，until 為不包含的截止時間；null 代表不限制該端日期。
     * beginnerOnly、availableOnly 為使用者勾選條件；paymentsReady 用於判斷付費活動是否能報名。
     * now 讓截止、活動結束及付款保留期限使用同一個查詢時間。
     * pageable 提供頁碼與每頁筆數；實作固定按開始時間、ID 升冪排序。
     * 回傳 Page<Event>，同時包含當頁活動與符合全部條件的總筆數，讓 Service 建立 API 回應。
     */
    Page<Event> searchPublic(List<List<String>> keywordGroups, LocalDateTime from, LocalDateTime until,
            boolean beginnerOnly, boolean availableOnly, boolean paymentsReady,
            LocalDateTime now, Pageable pageable);
    // 管理員活動查詢使用同一個自訂實作，但搜尋欄位與公開限制各自保留。
    Page<Event> searchAdmin(List<List<String>> groups, boolean editableOnly, LocalDateTime now, Pageable pageable);

}
