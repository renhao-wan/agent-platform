package io.github.renhaowan.platform.gateway.usertoken.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.renhaowan.platform.gateway.usertoken.entity.UserTokenOAuthState;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserTokenOAuthStateMapper extends BaseMapper<UserTokenOAuthState> {
}
