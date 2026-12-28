package com.yumu.insightfeed.dto;

import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ArticleResponseTest {

    private Article articleWithContent(String content) {
        FeedSource source = new FeedSource();
        source.setName("Hacker News");
        Article article = new Article(source, "A title", "https://example.com/a", "hash");
        article.setContent(content);
        return article;
    }

    @Test
    void excerptIsNullWhenContentMissing() {
        assertThat(ArticleResponse.from(articleWithContent(null)).excerpt()).isNull();
        assertThat(ArticleResponse.from(articleWithContent("   ")).excerpt()).isNull();
    }

    @Test
    void excerptCollapsesWhitespace() {
        ArticleResponse response = ArticleResponse.from(
                articleWithContent("  Hello\n\n  world   again  "));
        assertThat(response.excerpt()).isEqualTo("Hello world again");
        assertThat(response.sourceName()).isEqualTo("Hacker News");
    }

    @Test
    void tagsAreExposedSorted() {
        Article article = articleWithContent("body");
        article.setTags(java.util.Set.of("llm", "ai", "agents"));
        assertThat(ArticleResponse.from(article).tags())
                .containsExactly("agents", "ai", "llm");
        assertThat(ArticleResponse.from(articleWithContent("body")).tags())
                .isEmpty();
    }

    @Test
    void excerptTruncatesLongContentOnWordBoundary() {
        String longContent = "word ".repeat(200).trim();
        String excerpt = ArticleResponse.from(articleWithContent(longContent)).excerpt();
        assertThat(excerpt).isNotNull();
        assertThat(excerpt.length()).isLessThanOrEqualTo(ArticleResponse.EXCERPT_MAX_LENGTH + 1);
        assertThat(excerpt).endsWith("…");
        assertThat(excerpt).doesNotContain("  ");
    }
}
