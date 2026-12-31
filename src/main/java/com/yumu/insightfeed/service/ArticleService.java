package com.yumu.insightfeed.service;

import com.yumu.insightfeed.dto.ArticleResponse;
import com.yumu.insightfeed.repository.ArticleRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class ArticleService {

    private final ArticleRepository repository;

    public ArticleService(ArticleRepository repository) {
        this.repository = repository;
    }

    public Page<ArticleResponse> search(String keyword, String tag, Pageable pageable) {
        String safeKeyword = blankToNull(keyword), safeTag = blankToNull(tag);
        if ((safeKeyword != null && safeKeyword.length() > 200) || (safeTag != null && safeTag.length() > 128))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Filter too long");
        if (pageable.getOffset() > 20000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Page too large");
        var sort = pageable.getSort();
        if (sort.stream().anyMatch(x -> !java.util.Set.of("id","publishedAt","fetchedAt","title").contains(x.getProperty())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported sort");
        if (sort.getOrderFor("id") == null) sort = sort.and(org.springframework.data.domain.Sort.by(
                org.springframework.data.domain.Sort.Direction.DESC, "id"));
        var capped = org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), Math.min(100,pageable.getPageSize()), sort);
        return repository.search(safeKeyword == null ? null : safeKeyword.replace("!", "!!").replace("%", "!%").replace("_", "!_"), safeTag == null ? null : safeTag.toLowerCase(java.util.Locale.ROOT), capped)
                .map(ArticleResponse::from);
    }

    public ArticleResponse get(Long id) {
        return repository.findById(id)
                .map(ArticleResponse::from)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Article not found: " + id));
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
