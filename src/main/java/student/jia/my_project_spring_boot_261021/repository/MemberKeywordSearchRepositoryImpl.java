package student.jia.my_project_spring_boot_261021.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import student.jia.my_project_spring_boot_261021.entity.Member;

public class MemberKeywordSearchRepositoryImpl implements MemberKeywordSearchRepository {
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public Page<Member> searchKeywords(List<List<String>> groups, Pageable pageable) {
        // 每個詞可分別符合帳號、姓名或信箱；同時保留原有的會員 ID 降冪排序。
        StringBuilder conditions = new StringBuilder("FROM Member m WHERE 1 = 1");
        Map<String, Object> parameters = new LinkedHashMap<>();
        KeywordSearchConditions.append(conditions, parameters, groups, List.of("m.account", "m.name", "m.email"));
        TypedQuery<Member> results = entityManager.createQuery(
                "SELECT m " + conditions + " ORDER BY m.id DESC", Member.class);
        TypedQuery<Long> count = entityManager.createQuery("SELECT COUNT(m) " + conditions, Long.class);
        for (Map.Entry<String, Object> parameter : parameters.entrySet()) {
            results.setParameter(parameter.getKey(), parameter.getValue());
            count.setParameter(parameter.getKey(), parameter.getValue());
        }
        results.setFirstResult((int) pageable.getOffset());
        results.setMaxResults(pageable.getPageSize());
        // 總筆數使用相同條件且不分頁，避免只在目前一頁內搜尋。
        return new PageImpl<>(results.getResultList(), pageable, count.getSingleResult());
    }
}
