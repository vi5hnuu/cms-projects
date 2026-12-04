package com.example.shortener.links;

import com.example.shortener.codes.Base62;
import com.example.shortener.codes.CodePermutation;
import com.example.shortener.codes.IdBlocks;
import com.example.shortener.redirect.LinkCache;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** The write path of article 287, and the owner's management operations from article 286. */
@Service
public class LinkService {
    private final UrlValidator validator;
    private final SafetyCheck safety;
    private final AliasRules aliases;
    private final CodePermutation codes;
    private final IdBlocks ids;
    private final LinkRepository repo;
    private final LinkCache cache;

    public LinkService(UrlValidator validator, SafetyCheck safety, AliasRules aliases, CodePermutation codes,
                       IdBlocks ids, LinkRepository repo, LinkCache cache) {
        this.validator = validator;
        this.safety = safety;
        this.aliases = aliases;
        this.codes = codes;
        this.ids = ids;
        this.repo = repo;
        this.cache = cache;
    }

    public Link create(long ownerId, CreateLinkRequest req) {
        String url = validator.requireHttpUrl(req.longUrl());      // 400 if malformed or too long
        safety.requireNotBlocked(url);                             // 422 if on a malware/phishing list
        String code = req.alias() != null
                ? aliases.requireAllowed(req.alias())              // 4-30 chars, not the generated shape
                : Base62.encode(codes.permute(ids.next()), 8);     // ID from this server's block
        if (!repo.insertIfAbsent(code, url, ownerId, req.expiresAt()))
            throw new AliasTakenException(code);                   // 409; only aliases can get here
        return repo.find(code);
    }

    public Link get(long ownerId, String code) {
        return repo.findOwned(code, ownerId);
    }

    public List<Link> list(long ownerId, Instant beforeCreatedAt, String beforeCode, int limit) {
        return repo.listByOwner(ownerId, beforeCreatedAt, beforeCode, limit);
    }

    /** PATCH: disable or re-enable, and/or set a new expiry. The destination can never change. */
    public Link update(long ownerId, String code, LinkStatus newStatus, Instant newExpiry) {
        Link link = repo.findOwned(code, ownerId);
        if (newStatus != null) {
            if (newStatus != LinkStatus.ACTIVE && newStatus != LinkStatus.DISABLED)
                throw ApiException.badRequest("status can only be set to active or disabled");
            if (link.status() == LinkStatus.BLOCKED)
                throw new ApiException(HttpStatus.CONFLICT, "This link was blocked by trust and safety");
            repo.updateStatus(code, newStatus);
        }
        if (newExpiry != null) repo.updateExpiry(code, newExpiry);
        cache.evict(code);
        return repo.find(code);
    }

    /** DELETE retires the code: the row stays with status deleted, so the code is never reused. */
    public void delete(long ownerId, String code) {
        repo.findOwned(code, ownerId);
        repo.updateStatus(code, LinkStatus.DELETED);
        cache.evict(code);
    }

    /** Trust and safety: same cache handling as a disable, but the visitor sees a warning page. */
    public void block(String code) {
        repo.find(code);
        repo.updateStatus(code, LinkStatus.BLOCKED);
        cache.evict(code);
    }
}
