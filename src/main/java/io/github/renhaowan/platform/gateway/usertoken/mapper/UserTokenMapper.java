package io.github.renhaowan.platform.gateway.usertoken.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserToken;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserTokenMapper extends BaseMapper<UserToken> {
}
