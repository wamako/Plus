package com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics;

import com.google.gson.annotations.SerializedName;

public class LineVocal extends VocalMetadata {
    public final String Type = "Vocal";
    @SerializedName("OppositeAligned")
    public boolean oppositeAligned;
    @SerializedName("TranslatedText")
    public String translatedText;
    @SerializedName("TranslationLanguage")
    public String translationLanguage;
}
