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
        return repository.search(blankToNull(keyword), blankToNull(tag), pageable)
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
