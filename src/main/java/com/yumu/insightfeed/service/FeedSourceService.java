package com.yumu.insightfeed.service;

import com.yumu.insightfeed.dto.FeedSourceRequest;
import com.yumu.insightfeed.dto.FeedSourceResponse;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@Transactional
public class FeedSourceService {

    private final FeedSourceRepository repository;

    public FeedSourceService(FeedSourceRepository repository) {
        this.repository = repository;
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
        if (repository.existsByUrl(request.url())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A feed source with this URL already exists");
        }
        FeedSource source = new FeedSource(request.name(), request.url(), request.category());
        source.setEnabled(request.enabledOrDefault());
        return FeedSourceResponse.from(repository.save(source));
    }

    public FeedSourceResponse update(Long id, FeedSourceRequest request) {
        FeedSource source = findOrThrow(id);
        if (!source.getUrl().equals(request.url()) && repository.existsByUrl(request.url())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A feed source with this URL already exists");
        }
        source.setName(request.name());
        source.setUrl(request.url());
        source.setCategory(request.category());
        source.setEnabled(request.enabledOrDefault());
        return FeedSourceResponse.from(repository.save(source));
    }

    public void delete(Long id) {
        repository.delete(findOrThrow(id));
    }

    private FeedSource findOrThrow(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Feed source not found: " + id));
    }
}
