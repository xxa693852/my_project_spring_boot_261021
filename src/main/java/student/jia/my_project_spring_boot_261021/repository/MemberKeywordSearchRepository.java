package student.jia.my_project_spring_boot_261021.repository;

import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import student.jia.my_project_spring_boot_261021.entity.Member;

public interface MemberKeywordSearchRepository {
    // 只改查詢條件，不更改會員資料；呼叫前由 Service 驗證管理員身分。
    Page<Member> searchKeywords(List<List<String>> groups, Pageable pageable);
}
