package com.yumu.insightfeed.service;

import com.yumu.insightfeed.dto.FeedSourceRequest;
import com.yumu.insightfeed.dto.FeedSourceResponse;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;

@Service
@Transactional
public class FeedSourceService {

    private final FeedSourceRepository repository;
    private final FeedUrlValidator urlValidator;
    private final com.yumu.insightfeed.repository.ArticleRepository articles;

    public FeedSourceService(FeedSourceRepository repository, FeedUrlValidator urlValidator, com.yumu.insightfeed.repository.ArticleRepository articles) {
        this.repository = repository;
        this.urlValidator = urlValidator;
        this.articles = articles;
    }

    @Transactional(readOnly = true)
    public List<FeedSourceResponse> list() {
        return repository.findAll().stream()
                .map(FeedSourceResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public FeedSourceResponse get(Long id) {
        return FeedSourceResponse.from(findOrThrow(id));
    }

    public FeedSourceResponse create(FeedSourceRequest request) {
        validateUrl(request.url());
        if (repository.existsByUrl(request.url())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A feed source with this URL already exists");
        }
        FeedSource source = new FeedSource(request.name(), request.url(), request.category());
        source.setEnabled(request.enabledOrDefault());
        return FeedSourceResponse.from(repository.save(source));
    }

    public FeedSourceResponse update(Long id, FeedSourceRequest request) {
        validateUrl(request.url());
        FeedSource source = lockForEdit(id);
        if (!source.getUrl().equals(request.url()) && articles.existsBySourceId(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Source has article history; archive it and create a source with a different URL. Rename or re-enable the existing source by ID.");
        }
        if (!source.getUrl().equals(request.url()) && repository.existsByUrl(request.url())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A feed source with this URL already exists");
        }
        source.setName(request.name());
        source.setUrl(request.url());
        source.setCategory(request.category());
        if (request.enabled() != null) source.setEnabled(request.enabled());
        return FeedSourceResponse.from(repository.save(source));
    }

    public void delete(Long id) {
        FeedSource source = lockForEdit(id);
        if (articles.existsBySourceId(id)) {
            // Preserve already collected articles; disabling removes it from future runs.
            source.setEnabled(false);
            repository.save(source);
        } else {
            repository.delete(source);
        }
    }

    /**
     * Fail-fast SSRF syntax check (no DNS): http/https only, no
     * credentials, no literal private/loopback hosts. Hostname
     * resolution is checked again at fetch time, when DNS answers
     * are current — see {@link FeedUrlValidator}.
     */
    private void validateUrl(String url) {
        try {
            urlValidator.validateForStorage(url);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private FeedSource lockForEdit(Long id) {
        FeedSource source = repository.findForUpdate(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Feed source not found"));
        // Expired claims can be edited; the source revision and token fence
        // prevent a stale downloader from saving after the edit.
        if (source.getFetchClaimToken() != null && source.getFetchClaimUntil() != null
                && source.getFetchClaimUntil().isAfter(java.time.Instant.now()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Source fetch is in progress");
        return source;
    }

    private FeedSource findOrThrow(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Feed source not found: " + id));
    }
}
