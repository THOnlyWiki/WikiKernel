package cc.thonly.wikikernel.service.impl;

import cc.thonly.wikikernel.common.extension.EditSkill;
import cc.thonly.wikikernel.common.service.EditSkills;
import cc.thonly.wikikernel.plugin.PluginManager;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class EditSkillsImpl implements EditSkills {
    private final PluginManager plugins;

    public EditSkillsImpl(PluginManager plugins) { this.plugins = plugins; }

    @Override
    public List<EditSkill> available() { return plugins.extensions(EditSkill.class); }
}
