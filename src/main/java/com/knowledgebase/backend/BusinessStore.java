package com.knowledgebase.backend;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * ??????????????????? JSONB ??????????????????
 */
@Component
public class BusinessStore {
    /**
     * ???????????????????????????????????????
     */
    public static class Context {
        public final Map<String, Object> state;
        public final List<Map<String, Object>> units;
        public final Map<String, Object> user;
        public final List<String> listOrder;

        /**
         * ????????????????
         */
        Context(Map<String, Object> state, List<Map<String, Object>> units, Map<String, Object> user, List<String> listOrder) {
            this.state = state;
            this.units = units;
            this.user = user;
            this.listOrder = listOrder;
        }

        /**
         * ???????????
         */
        public String role() { return Jsons.str(user, "role"); }
        /**
         * ???????????????????
         */
        public String actor() { return Jsons.str(user, "username"); }
        /**
         * ?????????????
         */
        public Map<String, Object> object(String key) { return Jsons.object(state.get(key)); }
        /**
         * ?????????????
         */
        public List<Object> array(String key) { return Jsons.array(state.get(key)); }
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    /**
     * ?? JDBC ??????
     */
    public BusinessStore(JdbcTemplate jdbc, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.transaction = transaction;
    }

    /**
     * ?? knowledge_state ?????????????????????????????????? knowledge_units?
     */
    public <T> T run(Map<String, Object> user, Function<Context, T> action) {
        return transaction.execute(ignored -> {
            // 所有业务操作共用这一行快照；行锁让审批、授权和待办状态按请求顺序更新。
            List<Map<String, Object>> states = jdbc.query("SELECT payload FROM knowledge_state WHERE id = 1 FOR UPDATE",
                    (row, index) -> Jsons.parse(row.getString(1)));
            if (states.isEmpty()) throw new ApiException(503, "业务数据尚未初始化");
            Map<String, Object> state = states.getFirst();
            List<Map<String, Object>> units = jdbc.query("SELECT data FROM knowledge_units ORDER BY created_at DESC, id",
                    (row, index) -> Jsons.parse(row.getString(1)));
            List<String> listOrder = units.stream().map(unit -> Jsons.str(unit, "id")).toList();
            List<Object> order = Jsons.array(state.get("unitOrder"));
            // 业务操作使用上次保存的显示顺序，列表接口仍可通过 listOrder 取得数据库原始顺序。
            Map<String, Integer> positions = new HashMap<>();
            for (int i = 0; i < order.size(); i++) positions.put(Jsons.str(order.get(i)), i);
            units.sort(Comparator.comparingInt(unit -> positions.getOrDefault(Jsons.str(unit, "id"), Integer.MAX_VALUE)));
            String originalUnits = Jsons.write(units);
            Context context = new Context(state, units, user, listOrder);
            T result = action.apply(context);
            state.put("unitOrder", units.stream().map(unit -> Jsons.str(unit, "id")).toList());
            jdbc.update("UPDATE knowledge_state SET payload = ?::jsonb, updated_at = now() WHERE id = 1", Jsons.write(state));
            // 知识单元没有变化时避免整表同步；有变化时按本次列表删除、插入或更新。
            if (!Jsons.write(units).equals(originalUnits)) {
                String nextUnits = Jsons.write(units);
                jdbc.update("DELETE FROM knowledge_units WHERE id NOT IN "
                        + "(SELECT item->>'id' FROM jsonb_array_elements(?::jsonb) AS item)", nextUnits);
                jdbc.update("INSERT INTO knowledge_units (id, data) "
                        + "SELECT item->>'id', item FROM jsonb_array_elements(?::jsonb) AS item "
                        + "ON CONFLICT (id) DO UPDATE SET data = EXCLUDED.data", nextUnits);
            }
            return result;
        });
    }
}
