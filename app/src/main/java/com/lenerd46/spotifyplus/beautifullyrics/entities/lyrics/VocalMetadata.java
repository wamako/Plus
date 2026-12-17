package com.lenerd46.spotifyplus.beautifullyrics.entities.lyrics;

import androidx.annotation.Nullable;
import com.google.gson.annotations.SerializedName;

public class VocalMetadata extends TimeMetadata {
    @SerializedName("Text")
    public String text;
    @Nullable
    @SerializedName(value = "RomanizedText", alternate = {"romanizedText"})
    public String romanizedText;
}
