package cc.thonly.wikikernel.service;

import cc.thonly.wikikernel.common.access.AccessAction;
import cc.thonly.wikikernel.common.data.WikiPage;
import cc.thonly.wikikernel.common.data.WikiUser;
import cc.thonly.wikikernel.common.extension.EditContext;
import cc.thonly.wikikernel.web.WikiTitles;
import org.springframework.stereotype.Service;

@Service
public class PageEditPolicy {
    private final UserService users;
    private final WikiPageService pages;
    private final AccessControlService access;
    private final PermissionService permissions;
    private final BlockService blocks;
    private final TitleBlacklistService titles;
    private final EmailWhitelistService whitelist;
    private final EmailBlacklistService blacklist;
    private final SiteSettingsService settings;

    public PageEditPolicy(UserService users, WikiPageService pages, AccessControlService access,
            PermissionService permissions, BlockService blocks, TitleBlacklistService titles,
            EmailWhitelistService whitelist, EmailBlacklistService blacklist, SiteSettingsService settings) {
        this.users = users; this.pages = pages; this.access = access; this.permissions = permissions;
        this.blocks = blocks; this.titles = titles; this.whitelist = whitelist;
        this.blacklist = blacklist; this.settings = settings;
    }

    public boolean allows(EditContext context) {
        String title = context.title();
        if (WikiTitles.validate(title).isPresent()) return false;
        WikiUser user = context.viewer().loggedIn() ? users.findById(context.viewer().id()).orElse(null) : null;
        if (context.viewer().loggedIn() && user == null) return false;
        if (user != null && blocks.currentBlock(user).isPresent()) return false;
        WikiPage page = pages.getByTitle(title).orElse(null);
        boolean manager = user != null && permissions.canManage(user.getId());
        if (!access.can(page == null ? AccessAction.CREATE : AccessAction.EDIT, title, user)) return false;
        if (page != null && Boolean.TRUE.equals(page.getProtectedPage()) && !manager) return false;
        if (titles.check(title, page == null ? TitleBlacklistService.Operation.CREATE
                : TitleBlacklistService.Operation.EDIT, user).isPresent()) return false;
        if (!manager && (!whitelist.allows(user == null ? null : user.getEmail())
                || blacklist.blocked(user == null ? null : user.getEmail()))) return false;
        for (String prefix : java.util.List.of("用户:", "User:")) {
            if (title.regionMatches(true, 0, prefix, 0, prefix.length())) {
                String owner = title.substring(prefix.length()).split("/", 2)[0];
                if (!manager && (user == null || !owner.equalsIgnoreCase(user.getUsername()))
                        && !settings.getBoolean(SiteSettingsService.ALLOW_OTHER_USER_PAGE_EDIT, false)) return false;
            }
        }
        return true;
    }
}
