package com.lenerd46.spotifyplus.beautifullyrics.entities;

import com.google.gson.Gson;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.LineSyncedLyrics;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.LineVocal;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.SyllableVocalSet;
import java.util.ArrayList;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.ProviderLyrics;
import com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics.SyllableSyncedLyrics;
import com.lenerd46.spotifyplus.hooks.TimedLyricsParser;

/** Compatibility entry point for callers without a recording duration. */
public class LyricsParser {
    public ProviderLyrics parseLyrics(String xml) {
        try {
            var model = TimedLyricsParser.parse(TimedLyricsParser.Format.TTML, xml, 86_400_000, "TTML");
            double start = Double.POSITIVE_INFINITY, end = 0;
            boolean timedWords = "Syllable".equals(model.get("Type").getAsString());
            var content = new ArrayList<Object>();
            var gson = new Gson();
            for (var item : model.getAsJsonArray("Content")) {
                var row = item.getAsJsonObject();
                var lead = row.has("Lead") ? row.getAsJsonObject("Lead") : row;
                start = Math.min(start, lead.get("StartTime").getAsDouble());
                end = Math.max(end, lead.get("EndTime").getAsDouble());
                content.add(timedWords ? gson.fromJson(row, SyllableVocalSet.class) : gson.fromJson(row, LineVocal.class));
                if (row.has("Background")) for (var bg : row.getAsJsonArray("Background"))
                    end = Math.max(end, bg.getAsJsonObject().get("EndTime").getAsDouble());
            }
            var result = new ProviderLyrics();
            if (timedWords) {
                result.syllableLyrics = new SyllableSyncedLyrics();
                result.syllableLyrics.content = content;
                result.syllableLyrics.startTime = start;
                result.syllableLyrics.endTime = end;
            } else {
                result.lineLyrics = new LineSyncedLyrics();
                result.lineLyrics.content = content;
                result.lineLyrics.startTime = start;
                result.lineLyrics.endTime = end;
            }
            return result;
        } catch (IllegalArgumentException | UnsupportedOperationException malformed) {
            return null;
        }
    }
}
