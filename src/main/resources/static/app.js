"use strict";

/**
 * InsightFeed article browser.
 *
 * Vanilla JS, no build step and no external dependencies, so the page
 * works fully offline apart from calls to this app's own REST API.
 *
 * Security note: article titles, summaries and tags come from third-party
 * RSS feeds, so they are untrusted input. Everything rendered here is
 * inserted with textContent (never innerHTML), and article links are
 * only used when they parse as http/https URLs.
 */

const PAGE_SIZE = 12;

const state = {
  view: "articles",
  keyword: "",
  tag: "",
  page: 0,
  totalPages: 0,
  loading: false,
  digestLoading: false,
};

const listEl = document.getElementById("article-list");
const statusEl = document.getElementById("status");
const paginationEl = document.getElementById("pagination");
const prevBtn = document.getElementById("prev-page");
const nextBtn = document.getElementById("next-page");
const pageInfoEl = document.getElementById("page-info");
const fetchBtn = document.getElementById("fetch-btn");
const searchForm = document.getElementById("search-form");
const keywordInput = document.getElementById("keyword");
const activeFilterEl = document.getElementById("active-filter");
const activeTagEl = document.getElementById("active-tag");
const clearTagBtn = document.getElementById("clear-tag");
const tabArticlesBtn = document.getElementById("tab-articles");
const tabDigestBtn = document.getElementById("tab-digest");
const articlesViewEl = document.getElementById("articles-view");
const digestViewEl = document.getElementById("digest-view");
const digestStatusEl = document.getElementById("digest-status");
const digestSummaryEl = document.getElementById("digest-summary");
const digestHeadingEl = document.getElementById("digest-heading");
const digestCountsEl = document.getElementById("digest-counts");
const digestTagsWrapEl = document.getElementById("digest-tags-wrap");
const digestTagsEl = document.getElementById("digest-tags");
const digestSourcesWrapEl = document.getElementById("digest-sources-wrap");
const digestSourcesEl = document.getElementById("digest-sources");
const digestListEl = document.getElementById("digest-list");

function safeHttpUrl(raw) {
  try {
    const url = new URL(raw);
    return url.protocol === "http:" || url.protocol === "https:" ? url.href : null;
  } catch {
    return null;
  }
}

function formatDate(value) {
  if (!value) return "";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return "";
  return date.toLocaleDateString(undefined, {
    year: "numeric", month: "short", day: "numeric",
  });
}

function setStatus(message, isError = false) {
  statusEl.textContent = message;
  statusEl.classList.toggle("status-error", isError);
}

function stateBox(title, message, isError = false) {
  const box = document.createElement("div");
  box.className = isError ? "state-box state-error" : "state-box";
  const heading = document.createElement("h2");
  heading.textContent = title;
  const text = document.createElement("p");
  text.textContent = message;
  box.append(heading, text);
  return box;
}

function articleCard(article) {
  const card = document.createElement("article");
  card.className = "card";

  const meta = document.createElement("div");
  meta.className = "card-meta";
  if (article.sourceName) {
    const source = document.createElement("span");
    source.className = "card-source";
    source.textContent = article.sourceName;
    meta.append(source);
  }
  const published = formatDate(article.publishedAt || article.fetchedAt);
  if (published) {
    const time = document.createElement("time");
    time.textContent = published;
    meta.append(time);
  }
  if (meta.childNodes.length > 0) card.append(meta);

  const heading = document.createElement("h2");
  const href = safeHttpUrl(article.url);
  if (href) {
    const link = document.createElement("a");
    link.href = href;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    link.textContent = article.title || "Untitled";
    heading.append(link);
  } else {
    heading.textContent = article.title || "Untitled";
  }
  card.append(heading);

  const summaryText = article.aiSummary || article.excerpt;
  if (summaryText) {
    if (article.aiSummary) {
      const label = document.createElement("span");
      label.className = "summary-label";
      label.textContent = "AI summary";
      card.append(label);
    }
    const summary = document.createElement("p");
    summary.className = "card-summary";
    summary.textContent = summaryText;
    card.append(summary);
  }

  if (Array.isArray(article.tags) && article.tags.length > 0) {
    const tags = document.createElement("div");
    tags.className = "card-tags";
    for (const tag of article.tags) {
      const chip = document.createElement("button");
      chip.type = "button";
      chip.className = "tag-chip";
      chip.textContent = tag;
      chip.title = `Filter by tag: ${tag}`;
      chip.addEventListener("click", () => {
        state.tag = tag;
        state.page = 0;
        showView("articles");
        loadArticles();
      });
      tags.append(chip);
    }
    card.append(tags);
  }

  return card;
}

function renderPagination(data) {
  state.totalPages = data.totalPages || 0;
  if (state.totalPages <= 1) {
    paginationEl.hidden = true;
    return;
  }
  paginationEl.hidden = false;
  pageInfoEl.textContent = `Page ${data.number + 1} of ${state.totalPages} · ${data.totalElements} articles`;
  prevBtn.disabled = data.first;
  nextBtn.disabled = data.last;
}

function renderActiveFilter() {
  if (state.tag) {
    activeTagEl.textContent = state.tag;
    activeFilterEl.hidden = false;
  } else {
    activeFilterEl.hidden = true;
  }
}


function formatDigestDate(value) {
  // value is a plain YYYY-MM-DD date; parse as UTC so the displayed day
  // never shifts with the browser timezone.
  const parts = String(value || "").split("-").map(Number);
  if (parts.length !== 3 || parts.some(Number.isNaN)) return value || "";
  return new Date(Date.UTC(parts[0], parts[1] - 1, parts[2]))
    .toLocaleDateString(undefined, {
      weekday: "long", year: "numeric", month: "long", day: "numeric",
      timeZone: "UTC",
    });
}

function renderDigest(data) {
  const articles = Array.isArray(data.articles) ? data.articles : [];
  const topTags = Array.isArray(data.topTags) ? data.topTags : [];
  const sources = Array.isArray(data.sources) ? data.sources : [];

  digestHeadingEl.textContent = `Daily digest · ${formatDigestDate(data.date)}`;
  digestCountsEl.textContent = data.totalCount === 1
    ? "1 article today"
    : `${data.totalCount} articles today`;

  digestTagsEl.replaceChildren(...topTags.map(({ tag, count }) => {
    const chip = document.createElement("button");
    chip.type = "button";
    chip.className = "tag-chip";
    chip.textContent = `${tag} · ${count}`;
    chip.title = `Filter by tag: ${tag}`;
    chip.addEventListener("click", () => {
      state.tag = tag;
      state.page = 0;
      showView("articles");
      loadArticles();
    });
    return chip;
  }));
  digestTagsWrapEl.hidden = topTags.length === 0;

  digestSourcesEl.replaceChildren(...sources.map(({ sourceName, count }) => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.textContent = sourceName;
    const badge = document.createElement("span");
    badge.className = "source-count";
    badge.textContent = String(count);
    item.append(name, badge);
    return item;
  }));
  digestSourcesWrapEl.hidden = sources.length === 0;

  digestSummaryEl.hidden = false;

  if (articles.length === 0) {
    digestListEl.replaceChildren(stateBox(
      "No articles today yet",
      "Switch to All articles and click “Fetch latest”, or wait for the hourly scheduled fetch."
    ));
  } else {
    digestListEl.replaceChildren(...articles.map(articleCard));
  }
}

async function loadDigest() {
  if (state.digestLoading) return;
  state.digestLoading = true;
  digestStatusEl.textContent = "Loading today's digest…";
  digestStatusEl.classList.remove("status-error");
  try {
    const response = await fetch("/api/digest/daily");
    if (!response.ok) throw new Error(`Request failed (${response.status})`);
    renderDigest(await response.json());
    digestStatusEl.textContent = "";
  } catch (error) {
    digestSummaryEl.hidden = true;
    digestListEl.replaceChildren(stateBox(
      "Could not load the daily digest",
      "Something went wrong while talking to the API. Check that the server is running, then try again.",
      true
    ));
    digestStatusEl.textContent = `Error: ${error.message}`;
    digestStatusEl.classList.add("status-error");
  } finally {
    state.digestLoading = false;
  }
}

function showView(view) {
  state.view = view;
  const isDigest = view === "digest";
  articlesViewEl.hidden = isDigest;
  digestViewEl.hidden = !isDigest;
  tabArticlesBtn.classList.toggle("view-tab-active", !isDigest);
  tabDigestBtn.classList.toggle("view-tab-active", isDigest);
  tabArticlesBtn.setAttribute("aria-pressed", String(!isDigest));
  tabDigestBtn.setAttribute("aria-pressed", String(isDigest));
  if (isDigest) loadDigest();
}

let articlesRequest = null;
let articlesGeneration = 0;
async function loadArticles() {
  const generation = ++articlesGeneration;
  if (articlesRequest) articlesRequest.abort();
  articlesRequest = new AbortController();
  const controller = articlesRequest;
  state.loading = true;
  renderActiveFilter();
  setStatus("Loading articles…");
  listEl.replaceChildren(stateBox("Loading…", "Fetching the latest articles."));

  const params = new URLSearchParams({
    page: String(state.page),
    size: String(PAGE_SIZE),
  });
  if (state.keyword) params.set("keyword", state.keyword);
  if (state.tag) params.set("tag", state.tag);

  try {
    const response = await fetch(`/api/articles?${params.toString()}`, { signal: controller.signal });
    if (!response.ok) throw new Error(`Request failed (${response.status})`);
    const data = await response.json();
    if (generation !== articlesGeneration) return;
    const articles = Array.isArray(data.content) ? data.content : [];

    if (articles.length === 0) {
      const filtered = state.keyword || state.tag;
      listEl.replaceChildren(stateBox(
        filtered ? "No matching articles" : "No articles yet",
        filtered
          ? "Try a different keyword or clear the tag filter."
          : "Click “Fetch latest” to pull articles from your RSS sources now, or wait for the hourly scheduled fetch."
      ));
      setStatus("");
    } else {
      listEl.replaceChildren(...articles.map(articleCard));
      setStatus(`Showing ${articles.length} of ${data.totalElements} articles.`);
    }
    renderPagination(data);
  } catch (error) {
    if (generation !== articlesGeneration || error.name === "AbortError") return;
    listEl.replaceChildren(stateBox(
      "Could not load articles",
      "Something went wrong while talking to the API. Check that the server is running, then try again.",
      true
    ));
    paginationEl.hidden = true;
    setStatus(`Error: ${error.message}`, true);
  } finally {
    if (generation === articlesGeneration) state.loading = false;
  }
}

let adminToken = "";
async function fetchLatest() {
  if (!adminToken) adminToken = window.prompt("Enter the administrator token to fetch feeds (not saved):") || "";
  if (!adminToken) return;
  fetchBtn.disabled = true;
  const originalLabel = fetchBtn.textContent;
  fetchBtn.textContent = "Fetching…";
  setStatus("Fetching latest articles from all enabled sources…");
  try {
    const response = await fetch("/api/sources/fetch-all", { method: "POST", headers: { Authorization: "Bearer " + adminToken } });
    if (response.status === 401) adminToken = "";
    if (!response.ok) throw new Error(`Request failed (${response.status})`);
    const results = await response.json();
    const list = Array.isArray(results) ? results : [];
    const newCount = list.reduce((sum, r) => sum + (r.newCount || 0), 0);
    const duplicates = list.reduce((sum, r) => sum + (r.duplicateCount || 0), 0);
    const invalid = list.reduce((sum, r) => sum + (r.invalidCount || 0), 0);
    const deferred = list.reduce((sum, r) => sum + (r.truncatedCount || 0), 0);
    const entryFailures = list.reduce((sum, r) => sum + (r.failedCount || 0), 0);
    const remainingSources = Number(response.headers?.get("X-InsightFeed-Remaining-Sources") || "0");
    const failures = list.filter((r) => r.sourceStatus === "FAILED" || (!r.sourceStatus && r.error)).length;
    const partial = list.filter((r) => r.sourceStatus === "PARTIAL").length;
    const attemptedSources = list.filter((r) => r.sourceStatus !== "DEFERRED").length;
    let message = `Fetch complete: ${newCount} new, ${duplicates} duplicate(s), ${invalid} invalid, ${deferred} deferred across ${attemptedSources} attempted source(s).`;
    if (entryFailures > 0) message += ` ${entryFailures} entries failed.`;
    if (remainingSources > 0) message += ` ${remainingSources} source(s) deferred to later runs.`;
    if (partial > 0) message += ` ${partial} source(s) partially processed.`;
    if (failures > 0) message += ` ${failures} source(s) failed — see server logs.`;
    state.page = 0;
    await loadArticles();
    setStatus(message, (failures > 0 || partial > 0) && newCount === 0);
  } catch (error) {
    setStatus(`Fetch failed: ${error.message}`, true);
  } finally {
    fetchBtn.disabled = false;
    fetchBtn.textContent = originalLabel;
  }
}

searchForm.addEventListener("submit", (event) => {
  event.preventDefault();
  state.keyword = keywordInput.value.trim();
  state.page = 0;
  loadArticles();
});

clearTagBtn.addEventListener("click", () => {
  state.tag = "";
  state.page = 0;
  loadArticles();
});

prevBtn.addEventListener("click", () => {
  if (state.page > 0) {
    state.page -= 1;
    loadArticles();
  }
});

nextBtn.addEventListener("click", () => {
  if (state.page < state.totalPages - 1) {
    state.page += 1;
    loadArticles();
  }
});

fetchBtn.addEventListener("click", fetchLatest);

tabArticlesBtn.addEventListener("click", () => showView("articles"));
tabDigestBtn.addEventListener("click", () => showView("digest"));

loadArticles();
