package io.github.renhaowan.platform.common;

import java.util.List;
import java.util.function.Function;

/**
 * 管理端列表统一分页响应：当前页数据 + 满足筛选条件的总数。
 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    public static <T> PageResult<T> of(List<T> items, long total, PageQuery query) {
        return new PageResult<>(items == null ? List.of() : items, total, query.page(), query.size());
    }

    public <R> PageResult<R> map(Function<? super T, R> mapper) {
        List<R> mapped = items.stream().map(mapper).toList();
        return new PageResult<>(mapped, total, page, size);
    }
}
