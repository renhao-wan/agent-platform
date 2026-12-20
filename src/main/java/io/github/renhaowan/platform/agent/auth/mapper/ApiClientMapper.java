package io.github.renhaowan.platform.agent.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.renhaowan.platform.agent.auth.entity.ApiClient;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ApiClientMapper extends BaseMapper<ApiClient> {
}
