package io.github.renhaowan.platform.gateway.registry.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.renhaowan.platform.gateway.registry.SourceRegistryService;
import io.github.renhaowan.platform.gateway.registry.SourcePurgeService;
import io.github.renhaowan.platform.gateway.registry.entity.ToolSource;
import io.github.renhaowan.platform.gateway.registry.mapper.ToolSourceMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** 来源注册表门面：对外保持原接口，内部委托配置种子与来源命令服务。 */
@Service
public class SourceRegistryServiceImpl implements SourceRegistryService {

    private final SourceConfigSeedService seedService;
    private final SourceCommandService commandService;
    private final ToolSourceMapper sourceMapper;
    private final SourcePurgeService purgeService;

    public SourceRegistryServiceImpl(SourceConfigSeedService seedService,
                                     SourceCommandService commandService,
                                     ToolSourceMapper sourceMapper,
                                     SourcePurgeService purgeService) {
        this.seedService = seedService;
        this.commandService = commandService;
        this.sourceMapper = sourceMapper;
        this.purgeService = purgeService;
    }

    @Override
    public void seedFromConfig() {
        seedService.seedFromConfig();
    }

    @Override
    public List<ToolSource> listAll() {
        return sourceMapper.selectList(new QueryWrapper<ToolSource>().orderByAsc("source_key"));
    }

    @Override
    public List<ToolSource> listActive() {
        return sourceMapper.selectList(new QueryWrapper<ToolSource>()
                .eq("enabled", 1)
                .ne("status", ToolSource.STATUS_RETIRED)
                .orderByAsc("source_key"));
    }

    @Override
    public Optional<ToolSource> find(String sourceKey) {
        return Optional.ofNullable(sourceMapper.selectById(sourceKey));
    }

    @Override
    public ToolSource create(SourceCommand command) {
        return commandService.create(command);
    }

    @Override
    public Optional<ToolSource> update(String sourceKey, SourceCommand command) {
        return commandService.update(sourceKey, command);
    }

    @Override
    public boolean retire(String sourceKey) {
        return commandService.retire(sourceKey);
    }

    @Override
    public boolean purge(String sourceKey) {
        return purgeService.purge(sourceKey);
    }
}
