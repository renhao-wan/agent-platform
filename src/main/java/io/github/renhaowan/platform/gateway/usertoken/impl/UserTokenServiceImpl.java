package io.github.renhaowan.platform.gateway.usertoken.impl;

import io.github.renhaowan.platform.agent.auth.mapper.AppUserMapper;
import io.github.renhaowan.platform.common.PageQuery;
import io.github.renhaowan.platform.common.PageResult;
import io.github.renhaowan.platform.common.credential.CredentialEncryption;
import io.github.renhaowan.platform.gateway.credential.SourceConnectionService;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import io.github.renhaowan.platform.gateway.usertoken.OAuthTokenClient;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenProperties;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenService;
import io.github.renhaowan.platform.gateway.usertoken.UserTokenVerifier;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenBindCodeMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenMapper;
import io.github.renhaowan.platform.gateway.usertoken.mapper.UserTokenOAuthStateMapper;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** UserTokenService 门面：绑定、OAuth、状态查询/撤销分属独立用例服务，对外接口保持不变。 */
@Service
public class UserTokenServiceImpl implements UserTokenService {

    private final UserTokenBindingService bindingService;
    private final UserTokenOAuthService oauthService;
    private final UserTokenStateService stateService;

    @Autowired
    public UserTokenServiceImpl(UserTokenBindingService bindingService,
                                UserTokenOAuthService oauthService,
                                UserTokenStateService stateService) {
        this.bindingService = bindingService;
        this.oauthService = oauthService;
        this.stateService = stateService;
    }

    UserTokenServiceImpl(SourceConnectionService connectionService,
                         UserTokenMapper tokenMapper,
                         UserTokenBindCodeMapper bindCodeMapper,
                         UserTokenOAuthStateMapper oauthStateMapper,
                         AppUserMapper appUserMapper,
                         ToolSourceMapper toolSourceMapper,
                         CredentialEncryption encryption,
                         UserTokenVerifier verifier,
                         OAuthTokenClient oauthTokenClient,
                         UserTokenProperties properties,
                         Clock clock) {
        UserTokenStore store = new UserTokenStore(tokenMapper, bindCodeMapper, encryption, clock);
        UserTokenOAuthSupport oauthSupport = new UserTokenOAuthSupport(connectionService, properties);
        this.bindingService = new UserTokenBindingService(connectionService, store, appUserMapper,
                toolSourceMapper, verifier, properties, oauthSupport);
        this.oauthService = new UserTokenOAuthService(connectionService, store, oauthStateMapper,
                verifier, oauthTokenClient, properties, oauthSupport);
        this.stateService = new UserTokenStateService(store, tokenMapper, appUserMapper);
    }

    @Override
    public String issueBindLink(String sourceKey, Long userId) {
        return bindingService.issueBindLink(sourceKey, userId);
    }

    @Override
    public BindCodeView inspectBindCode(String code) {
        return bindingService.inspectBindCode(code);
    }

    @Override
    public BindResult bind(String code, String token) {
        return bindingService.bind(code, token);
    }

    @Override
    public String startOAuth(String bindCode) {
        return oauthService.startOAuth(bindCode);
    }

    @Override
    public BindResult completeOAuth(String state, String code, String error) {
        return oauthService.completeOAuth(state, code, error);
    }

    @Override
    public Resolution resolveForInvocation(String sourceKey, Long userId) {
        return stateService.resolveForInvocation(sourceKey, userId);
    }

    @Override
    public TokenStatus tokenStatus(String sourceKey, Long userId) {
        return stateService.tokenStatus(sourceKey, userId);
    }

    @Override
    public void markInvalid(String sourceKey, Long userId, String failedToken, String reason) {
        stateService.markInvalid(sourceKey, userId, failedToken, reason);
    }

    @Override
    public PageResult<BindingView> page(String sourceKey, Long userId, PageQuery page,
                                        String keyword, String status) {
        return stateService.page(sourceKey, userId, page, keyword, status);
    }

    @Override
    public boolean revoke(String sourceKey, Long userId) {
        return stateService.revoke(sourceKey, userId);
    }

    @Override
    public List<String> listBindableSources() {
        return bindingService.listBindableSources();
    }

    static String sha256(String value) {
        return UserTokenSupport.sha256(value);
    }
}
