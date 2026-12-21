package org.magic.accountService.api;

import java.time.LocalDateTime;
import java.util.List;

import org.bson.codecs.pojo.annotations.BsonId;
import org.bson.codecs.pojo.annotations.BsonProperty;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import io.quarkus.mongodb.panache.common.MongoEntity;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * User account entity. Stores Google OAuth identity info, display name,
 * and references to the user's saved decks.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@JsonPropertyOrder({ "accountID", "email", "displayName", "googleSub", "deckIDs", "donor", "createdAt" })
@MongoEntity(collection = "Accounts")
public class Account {

    @BsonId
    @JsonProperty("accountID")
    private String accountID;

    @BsonProperty("email")
    @JsonIgnore
    private String email;

    @BsonProperty("displayName")
    @JsonProperty("displayName")
    private String displayName;

    @BsonProperty("googleSub")
    @JsonIgnore
    private String googleSub;

    @JsonProperty("deckIDs")
    private List<String> deckIDs;

    @BsonProperty("createdAt")
    @JsonProperty("createdAt")
    private LocalDateTime createdAt;

    /** True once the account has at least one recorded donation. */
    @BsonProperty("donor")
    @JsonProperty("donor")
    private Boolean donor;
}
