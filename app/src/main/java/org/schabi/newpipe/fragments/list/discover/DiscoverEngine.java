package org.schabi.newpipe.fragments.list.discover;

import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.NewPipeDatabase;
import org.schabi.newpipe.database.stream.StreamStatisticsEntry;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.kiosk.KioskExtractor;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.search.SearchExtractor;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Builds the discovery feed: related videos of watched history, topic searches in Vietnam and
 * abroad, and trending charts of several countries. Blocking; call from a background thread.
 */
public final class DiscoverEngine {
    private static final String TAG = "DiscoverEngine";

    public enum Mode { ALL, FOR_YOU, HOT, TOPIC }

    private static final String[] HOT_COUNTRIES = {"VN", "US", "JP", "KR", "GB", "IN", "FR", "BR"};
    private static final String[] FOREIGN_COUNTRIES = {"US", "GB", "CA", "AU"};
    // Kept small on purpose: the target device is a low-end tablet.
    private static final int PARALLEL_REQUESTS = 2;
    private static final int PER_SOURCE = 8;
    private static final int MAX_AGE_DAYS = 120;
    private static final int HISTORY_SEEDS = 20;

    private final Context context;
    private final StreamingService service = ServiceList.YouTube;
    private final Random random = new Random();
    private final ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_REQUESTS);

    private final Set<String> seenUrls = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> watchedUrls = new HashSet<>();
    private final Set<String> watchedUploaders = new HashSet<>();
    private final List<String> historySeeds = new ArrayList<>();
    private final List<String> hotKiosks = new ArrayList<>();
    private boolean historyLoaded = false;
    private int seedCursor = 0;
    private int topicCursor = 0;
    private int hotCursor = 0;
    private int batchCount = 0;

    public DiscoverEngine(@NonNull final Context context) {
        this.context = context.getApplicationContext();
    }

    public void reset() {
        seenUrls.clear();
        historyLoaded = false;
        seedCursor = 0;
    }

    public void shutdown() {
        pool.shutdownNow();
    }

    public boolean hasHistory() {
        ensureHistory();
        return !historySeeds.isEmpty();
    }

    @NonNull
    public List<InfoItem> nextBatch(@NonNull final Mode mode, @Nullable final String topicId)
            throws Exception {
        ensureHistory();
        final List<Callable<List<StreamInfoItem>>> jobs = new ArrayList<>();
        switch (mode) {
            case FOR_YOU:
                addHistoryJobs(jobs, 2);
                if (jobs.isEmpty()) {
                    addTopicJobs(jobs, 3);
                }
                break;
            case HOT:
                addHotJobs(jobs, 2);
                break;
            case TOPIC:
                final DiscoverTopics.Topic topic = findTopic(topicId);
                if (topic != null) {
                    jobs.add(() -> searchTopic(topic, false));
                    jobs.add(() -> searchTopic(topic, true));
                }
                break;
            case ALL:
            default:
                // 3 requests per page: 1 similar-to-history, 1-2 topics, hot every other page
                addHistoryJobs(jobs, 1);
                addTopicJobs(jobs, jobs.isEmpty() ? 2 : 1);
                if ((batchCount % 2) == 0) {
                    addHotJobs(jobs, 1);
                } else {
                    addTopicJobs(jobs, 1);
                }
                break;
        }
        batchCount++;
        return interleave(runAll(jobs));
    }

    // ---------------------------------------------------------------------------------------

    private void addHistoryJobs(final List<Callable<List<StreamInfoItem>>> jobs, final int n) {
        for (int i = 0; i < n && !historySeeds.isEmpty(); i++) {
            final String title = historySeeds.get(seedCursor++ % historySeeds.size());
            jobs.add(() -> similar(title));
        }
    }

    private void addTopicJobs(final List<Callable<List<StreamInfoItem>>> jobs, final int n) {
        final List<DiscoverTopics.Topic> topics = new ArrayList<>(DiscoverTopics.ALL);
        if (topicCursor == 0) {
            Collections.shuffle(topics, random);
        }
        for (int i = 0; i < n; i++) {
            final DiscoverTopics.Topic topic = topics.get(random.nextInt(topics.size()));
            final boolean foreign = (topicCursor++ % 2) == 1;
            jobs.add(() -> searchTopic(topic, foreign));
        }
    }

    private void addHotJobs(final List<Callable<List<StreamInfoItem>>> jobs, final int n)
            throws Exception {
        if (hotKiosks.isEmpty()) {
            for (final String id : service.getKioskList().getAvailableKiosks()) {
                // live streams are heavy to play and rarely "discoveries"
                if (!"live".equalsIgnoreCase(id)) {
                    hotKiosks.add(id);
                }
            }
        }
        if (hotKiosks.isEmpty()) {
            return;
        }
        for (int i = 0; i < n; i++) {
            final String kiosk = hotKiosks.get(random.nextInt(hotKiosks.size()));
            final String country = HOT_COUNTRIES[hotCursor++ % HOT_COUNTRIES.length];
            jobs.add(() -> hot(kiosk, country));
        }
    }

    @Nullable
    private static DiscoverTopics.Topic findTopic(@Nullable final String id) {
        for (final DiscoverTopics.Topic t : DiscoverTopics.ALL) {
            if (t.id.equals(id)) {
                return t;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------

    private void ensureHistory() {
        if (historyLoaded) {
            return;
        }
        historyLoaded = true;
        historySeeds.clear();
        try {
            final List<StreamStatisticsEntry> stats = NewPipeDatabase.getInstance(context)
                    .streamHistoryDAO().getStatistics().blockingFirst();
            stats.sort((a, b) -> b.getLatestAccessDate().compareTo(a.getLatestAccessDate()));
            for (final StreamStatisticsEntry e : stats) {
                final String url = e.getStreamEntity().getUrl();
                watchedUrls.add(url);
                final String uploader = e.getStreamEntity().getUploaderUrl();
                if (uploader != null) {
                    watchedUploaders.add(uploader);
                }
                if (historySeeds.size() < HISTORY_SEEDS
                        && e.getStreamEntity().getServiceId() == service.getServiceId()) {
                    historySeeds.add(e.getStreamEntity().getTitle());
                }
            }
            Collections.shuffle(historySeeds, random);
        } catch (final Exception e) {
            Log.w(TAG, "Could not read history", e);
        }
    }

    /**
     * Videos similar to a watched one. Uses a plain search on the title's key words: loading the
     * full stream page for its related list would also fetch and decode YouTube's player, which
     * is far too heavy for the tablet.
     */
    private List<StreamInfoItem> similar(final String title) throws Exception {
        final StringBuilder query = new StringBuilder();
        int words = 0;
        for (final String w : title.split("[\\s|\\-–:,.!?()\\[\\]#\"']+")) {
            if (w.length() > 2 && words < 5) {
                query.append(w).append(' ');
                words++;
            }
        }
        if (words == 0) {
            return new ArrayList<>();
        }
        final SearchExtractor extractor = service.getSearchExtractor(query.toString().trim(),
                List.of(YoutubeSearchQueryHandlerFactory.VIDEOS), "");
        extractor.fetchPage();
        final List<StreamInfoItem> out = new ArrayList<>();
        for (final InfoItem item : extractor.getInitialPage().getItems()) {
            if (item instanceof StreamInfoItem && acceptable((StreamInfoItem) item, false)) {
                out.add((StreamInfoItem) item);
            }
        }
        return take(out, PER_SOURCE);
    }

    private List<StreamInfoItem> searchTopic(final DiscoverTopics.Topic topic,
                                             final boolean foreign) throws Exception {
        final List<String> queries = foreign ? topic.queriesEn : topic.queriesVi;
        final String query = queries.get(random.nextInt(queries.size()));
        final SearchExtractor extractor = service.getSearchExtractor(query,
                List.of(YoutubeSearchQueryHandlerFactory.VIDEOS), "");
        if (foreign) {
            final String country =
                    FOREIGN_COUNTRIES[random.nextInt(FOREIGN_COUNTRIES.length)];
            extractor.forceLocalization(new Localization("en", country));
            extractor.forceContentCountry(new ContentCountry(country));
        } else {
            extractor.forceLocalization(new Localization("vi", "VN"));
            extractor.forceContentCountry(new ContentCountry("VN"));
        }
        extractor.fetchPage();
        final List<StreamInfoItem> out = new ArrayList<>();
        for (final InfoItem item : extractor.getInitialPage().getItems()) {
            if (item instanceof StreamInfoItem && acceptable((StreamInfoItem) item, true)) {
                out.add((StreamInfoItem) item);
            }
        }
        // Discovery: prefer channels never watched, then fresher and more viewed videos.
        out.sort((a, b) -> Double.compare(score(b), score(a)));
        return take(out.subList(0, Math.min(out.size(), PER_SOURCE * 2)), PER_SOURCE);
    }

    private List<StreamInfoItem> hot(final String kioskId, final String country)
            throws Exception {
        final KioskExtractor<?> extractor =
                service.getKioskList().getExtractorById(kioskId, null);
        extractor.forceContentCountry(new ContentCountry(country));
        extractor.fetchPage();
        final List<StreamInfoItem> out = new ArrayList<>();
        for (final Object item : extractor.getInitialPage().getItems()) {
            if (item instanceof StreamInfoItem && acceptable((StreamInfoItem) item, false)) {
                out.add((StreamInfoItem) item);
            }
        }
        return take(out, PER_SOURCE);
    }

    // ---------------------------------------------------------------------------------------

    private boolean acceptable(final StreamInfoItem item, final boolean requireFresh) {
        final String url = item.getUrl();
        if (url == null || watchedUrls.contains(url) || seenUrls.contains(url)) {
            return false;
        }
        if (item.isShortFormContent() || item.getStreamType() != StreamType.VIDEO_STREAM) {
            return false;
        }
        final long duration = item.getDuration();
        if (duration > 0 && duration < 60) {
            return false;
        }
        if (requireFresh && item.getUploadDate() != null) {
            final OffsetDateTime limit = OffsetDateTime.now().minusDays(MAX_AGE_DAYS);
            return item.getUploadDate().offsetDateTime().isAfter(limit);
        }
        return true;
    }

    private double score(final StreamInfoItem item) {
        double s = Math.log10(Math.max(1, item.getViewCount()));
        if (item.getUploaderUrl() != null && !watchedUploaders.contains(item.getUploaderUrl())) {
            s += 2;
        }
        if (item.getUploadDate() != null) {
            final long ageDays = java.time.Duration.between(
                    item.getUploadDate().offsetDateTime(), OffsetDateTime.now()).toDays();
            s += Math.max(0, 2 - ageDays / 30.0);
        }
        return s + random.nextDouble();
    }

    private List<StreamInfoItem> take(final List<StreamInfoItem> items, final int n) {
        final List<StreamInfoItem> copy = new ArrayList<>(items);
        if (copy.size() > n) {
            Collections.shuffle(copy, random);
        }
        return new ArrayList<>(copy.subList(0, Math.min(n, copy.size())));
    }

    private List<List<StreamInfoItem>> runAll(final List<Callable<List<StreamInfoItem>>> jobs)
            throws Exception {
        final List<Future<List<StreamInfoItem>>> futures = new ArrayList<>();
        for (final Callable<List<StreamInfoItem>> job : jobs) {
            futures.add(pool.submit(job));
        }
        final List<List<StreamInfoItem>> results = new ArrayList<>();
        Exception lastError = null;
        for (final Future<List<StreamInfoItem>> f : futures) {
            try {
                results.add(f.get(25, TimeUnit.SECONDS));
            } catch (final Exception e) {
                // one failing source must not break the whole page
                Log.w(TAG, "Discover source failed", e);
                lastError = e;
            }
        }
        if (results.isEmpty() && lastError != null) {
            throw lastError;
        }
        return results;
    }

    private List<InfoItem> interleave(final List<List<StreamInfoItem>> lists) {
        final List<InfoItem> out = new ArrayList<>();
        boolean added = true;
        for (int i = 0; added; i++) {
            added = false;
            for (final List<StreamInfoItem> list : lists) {
                if (i < list.size()) {
                    final StreamInfoItem item = list.get(i);
                    if (seenUrls.add(item.getUrl())) {
                        out.add(item);
                    }
                    added = true;
                }
            }
        }
        return out;
    }
}
