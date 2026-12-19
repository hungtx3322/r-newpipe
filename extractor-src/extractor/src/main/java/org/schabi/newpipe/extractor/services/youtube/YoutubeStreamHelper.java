package org.schabi.newpipe.extractor.services.youtube;

import com.grack.nanojson.JsonBuilder;
import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonWriter;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.utils.JsonUtils;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.schabi.newpipe.extractor.NewPipe.getDownloader;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.CONTENT_CHECK_OK;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.CPN;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.DISABLE_PRETTY_PRINT_PARAMETER;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.RACY_CHECK_OK;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.VIDEO_ID;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.YOUTUBEI_V1_GAPIS_URL;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.YOUTUBEI_V1_URL;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.generateTParameter;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getClientVersion;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getValidJsonResponseBody;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getYouTubeHeaders;
import static org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.prepareJsonBuilder;

public final class YoutubeStreamHelper {

    private static final String PLAYER = "player";

    private YoutubeStreamHelper() {
    }

    @Nonnull
    public static JsonObject getWebMetadataPlayerResponse(
            @Nonnull final Localization localization,
            @Nonnull final ContentCountry contentCountry,
            @Nonnull final String videoId) throws IOException, ExtractionException {
        final InnertubeClientRequestInfo innertubeClientRequestInfo =
                InnertubeClientRequestInfo.ofWebClient();
        innertubeClientRequestInfo.clientInfo.clientVersion = getClientVersion();

        final Map<String, List<String>> headers = getYouTubeHeaders();

        // We must always pass a valid visitorData to get valid player responses, which needs to be
        // got from YouTube
        innertubeClientRequestInfo.clientInfo.visitorData =
                YoutubeParsingHelper.getVisitorDataFromInnertube(innertubeClientRequestInfo,
                        localization, contentCountry, headers, YOUTUBEI_V1_URL, null, false);

        final JsonBuilder<JsonObject> builder = prepareJsonBuilder(localization, contentCountry,
                innertubeClientRequestInfo, null);

        addVideoIdCpnAndOkChecks(builder, videoId, null);

        final byte[] body = JsonWriter.string(builder.done())
                .getBytes(StandardCharsets.UTF_8);

        final String url = YOUTUBEI_V1_URL + PLAYER + "?" + DISABLE_PRETTY_PRINT_PARAMETER
                + "&$fields=microformat,videoDetails.thumbnail.thumbnails,videoDetails.videoId";

        return JsonUtils.toJsonObject(getValidJsonResponseBody(
                getDownloader().postWithContentTypeJson(
                        url, headers, body, localization)));
    }

    /**
     * R-NewPipe: one anonymous visitor is kept for a while, like a real device does. Asking for
     * a brand new visitor before every video looks like a bot to YouTube.
     */
    /**
     * R-NewPipe: videos whose visionOS stream URLs were refused (HTTP 403, e.g. behind a VPN);
     * their next load asks the Android VR client first.
     */
    private static final java.util.Set<String> PREFER_ANDROID_VR =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    public static void preferAndroidVr(@Nonnull final String videoId) {
        PREFER_ANDROID_VR.add(videoId);
    }

    public static boolean prefersAndroidVr(@Nonnull final String videoId) {
        return PREFER_ANDROID_VR.contains(videoId);
    }

    private static final long VISITOR_TTL_MS = 6 * 60 * 60 * 1000L;
    private static final Map<String, String> VISITORS = new java.util.HashMap<>();
    private static final Map<String, Long> VISITOR_TIMES = new java.util.HashMap<>();

    private static synchronized String visitorFor(
            @Nonnull final InnertubeClientRequestInfo info,
            @Nonnull final Localization localization,
            @Nonnull final ContentCountry contentCountry,
            @Nonnull final Map<String, List<String>> headers,
            final boolean fresh) throws IOException, ExtractionException {
        final String client = info.clientInfo.clientName;
        final Long at = VISITOR_TIMES.get(client);
        if (!fresh && at != null && System.currentTimeMillis() - at < VISITOR_TTL_MS) {
            return VISITORS.get(client);
        }
        final String v = YoutubeParsingHelper.getVisitorDataFromInnertube(info, localization,
                contentCountry, headers, YOUTUBEI_V1_URL, null, false);
        VISITORS.put(client, v);
        VISITOR_TIMES.put(client, System.currentTimeMillis());
        return v;
    }

    public static JsonObject getVisionOsPlayerResponse(@Nonnull final ContentCountry contentCountry,
                                                       @Nonnull final Localization localization,
                                                       @Nonnull final String videoId,
                                                       @Nonnull final String cpn)
            throws IOException, ExtractionException {
        return getVisionOsPlayerResponse(contentCountry, localization, videoId, cpn, false);
    }

    public static JsonObject getVisionOsPlayerResponse(@Nonnull final ContentCountry contentCountry,
                                                       @Nonnull final Localization localization,
                                                       @Nonnull final String videoId,
                                                       @Nonnull final String cpn,
                                                       final boolean freshVisitor)
            throws IOException, ExtractionException {
        final InnertubeClientRequestInfo innertubeClientRequestInfo =
                InnertubeClientRequestInfo.ofVisionOsClient();

        final Map<String, List<String>> headers = Map.of("User-Agent",
                List.of(getVisionOsUserAgent(localization)), "X-Goog-Api-Format-Version",
                List.of("2"));

        // We must always pass a valid visitorData to get valid player responses, which needs to be
        // got from YouTube
        innertubeClientRequestInfo.clientInfo.visitorData = visitorFor(innertubeClientRequestInfo,
                localization, contentCountry, headers, freshVisitor);

        final JsonBuilder<JsonObject> builder = prepareJsonBuilder(localization, contentCountry,
                innertubeClientRequestInfo, null);

        addVideoIdCpnAndOkChecks(builder, videoId, cpn);

        final byte[] body = JsonWriter.string(builder.done())
                .getBytes(StandardCharsets.UTF_8);

        final String url = YOUTUBEI_V1_GAPIS_URL + PLAYER + "?" + DISABLE_PRETTY_PRINT_PARAMETER
                + "&t=" + generateTParameter() + "&id=" + videoId;

        return JsonUtils.toJsonObject(getValidJsonResponseBody(
                getDownloader().postWithContentTypeJson(url, headers, body, localization)));
    }

    /** R-NewPipe: fallback when visionOS is refused with "Sign in to confirm you're not a bot". */
    public static JsonObject getAndroidVrPlayerResponse(
            @Nonnull final ContentCountry contentCountry,
            @Nonnull final Localization localization,
            @Nonnull final String videoId,
            @Nonnull final String cpn) throws IOException, ExtractionException {
        final InnertubeClientRequestInfo info = InnertubeClientRequestInfo.ofAndroidVrClient();
        final Map<String, List<String>> headers = Map.of(
                "User-Agent", List.of(YoutubeParsingHelper.getAndroidVrUserAgent()),
                "X-Goog-Api-Format-Version", List.of("2"));
        info.clientInfo.visitorData = visitorFor(info, localization, contentCountry, headers,
                false);
        final JsonBuilder<JsonObject> builder = prepareJsonBuilder(localization, contentCountry,
                info, null);
        addVideoIdCpnAndOkChecks(builder, videoId, cpn);
        final byte[] body = JsonWriter.string(builder.done()).getBytes(StandardCharsets.UTF_8);
        final String url = YOUTUBEI_V1_GAPIS_URL + PLAYER + "?" + DISABLE_PRETTY_PRINT_PARAMETER
                + "&t=" + generateTParameter() + "&id=" + videoId;
        return JsonUtils.toJsonObject(getValidJsonResponseBody(
                getDownloader().postWithContentTypeJson(url, headers, body, localization)));
    }

    private static void addVideoIdCpnAndOkChecks(@Nonnull final JsonBuilder<JsonObject> builder,
                                                 @Nonnull final String videoId,
                                                 @Nullable final String cpn) {
        builder.value(VIDEO_ID, videoId);

        if (cpn != null) {
            builder.value(CPN, cpn);
        }

        builder.value(CONTENT_CHECK_OK, true)
                .value(RACY_CHECK_OK, true);
    }
}
