package student.jia.my_project_spring_boot_261021.repository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

import student.jia.my_project_spring_boot_261021.entity.Event;
import java.util.List;


import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;

/**
 * 活動查詢與搜尋介面；Page 回傳當頁內容與總筆數，List 則回傳查詢結果清單。
 * 需要修改或檢查名額的流程使用鎖定查詢，鎖會持續到呼叫端交易結束。
 */
// 公開分詞搜尋由繼承的 PublicEventSearchRepository 提供；Spring Data 會接上對應的 Impl 實作。
public interface EventRepository extends JpaRepository<Event, Long>, PublicEventSearchRepository {


 // 依活動 ID 和狀態查詢
    Optional<Event> findByIdAndStatus(Long id, String status);


// 鎖定指定活動，直到呼叫端的交易結束
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM Event e WHERE e.id = :id")
    Optional<Event> findByIdForUpdate(@Param("id") Long id);

    // 查詢指定狀態的活動，開始時間由近到遠排列
List<Event> findByStatusOrderByStartAtAsc(String status);

    // 公開列表用：排除隱藏與已結束活動，並以開始時間、ID 固定排序。
    List<Event> findByStatusAndHiddenFromPublicListFalseAndEndAtAfterOrderByStartAtAscIdAsc(
            String status, LocalDateTime now);

}
