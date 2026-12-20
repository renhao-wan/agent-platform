package io.github.renhaowan.platform.common;

/**
 * 管理端列表统一分页参数：page 从 1 开始，size 默认 10、最大 100。
 */
public record PageQuery(int page, int size) {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_SIZE = 10;
    public static final int MAX_SIZE = 100;

    public static PageQuery of(Integer page, Integer size) {
        int p = page == null ? DEFAULT_PAGE : page;
        int s = size == null ? DEFAULT_SIZE : size;
        if (p < 1) {
            throw new IllegalArgumentException("page 必须是不小于 1 的整数");
        }
        if (s < 1 || s > MAX_SIZE) {
            throw new IllegalArgumentException("size 必须是 1-" + MAX_SIZE + " 的整数");
        }
        return new PageQuery(p, s);
    }

    public long offset() {
        return (long) (page - 1) * size;
    }

    /** PostgreSQL 分页子句；page/size 已校验为整数，不存在拼接注入面。 */
    public String limitClause() {
        return "LIMIT " + size + " OFFSET " + offset();
    }
}
