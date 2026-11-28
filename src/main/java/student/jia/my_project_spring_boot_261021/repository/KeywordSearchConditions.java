package student.jia.my_project_spring_boot_261021.repository;

import java.util.List;
import java.util.Map;

/** 共用查詢條件組合：只接受程式指定的欄位，使用者文字一律透過參數綁定。 */
public final class KeywordSearchConditions {
    private KeywordSearchConditions() {
    }

    public static void append(StringBuilder conditions, Map<String, Object> parameters,
            List<List<String>> groups, List<String> fields) {
        // 不同搜尋詞用 AND，同一個詞的不同寫法與欄位用 OR；先篩選再由呼叫端分頁。
        for (int groupIndex = 0; groupIndex < groups.size(); groupIndex++) {
            conditions.append(" AND (");
            List<String> alternatives = groups.get(groupIndex);
            for (int termIndex = 0; termIndex < alternatives.size(); termIndex++) {
                if (termIndex > 0) {
                    conditions.append(" OR ");
                }
                String parameter = "term" + groupIndex + "_" + termIndex;
                for (int fieldIndex = 0; fieldIndex < fields.size(); fieldIndex++) {
                    if (fieldIndex > 0) {
                        conditions.append(" OR ");
                    }
                    conditions.append("LOWER(").append(fields.get(fieldIndex)).append(") LIKE :")
                            .append(parameter).append(" ESCAPE '!'");
                }
                // ! 是跳脫字元；使用者輸入的 %、_ 仍當成一般文字，不當成萬用字元。
                String term = alternatives.get(termIndex);
                String pattern = "%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
                parameters.put(parameter, pattern);
            }
            conditions.append(")");
        }
    }
}
