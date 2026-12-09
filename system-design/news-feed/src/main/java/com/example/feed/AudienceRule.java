package com.example.feed;

import org.springframework.stereotype.Component;

/**
 * The full visibility rule of article 295: not deleted, no block either way, and the viewer is the
 * author or in the audience. The feed's read path runs it only when the cheap checks can't decide.
 */
@Component
class AudienceRule {
    boolean allows(String viewer, PostMeta m, ViewerGraph g) {
        if (m.deleted() || g.blockedEitherWay(m.authorId())) return false;
        if (viewer.equals(m.authorId())) return true;
        return switch (m.audience()) {
            case PUBLIC -> true;
            case FRIENDS -> g.isFriend(m.authorId());
            case LIST -> g.inList(m.listId());
            case ONLY_ME -> false;
        };
    }
}
