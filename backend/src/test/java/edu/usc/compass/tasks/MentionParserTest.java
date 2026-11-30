package edu.usc.compass.tasks;

import edu.usc.compass.teams.model.TeamModels.Membership;
import edu.usc.compass.teams.model.TeamRole;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The @mention rule documented on MentionParser. Owner: Adam. */
class MentionParserTest {

    private final MentionParser parser = new MentionParser();
    private final List<Membership> team = List.of(
            member(1, "Ada"), member(2, "Ada Lovelace"), member(3, "José  Núñez"), member(4, "Lena"),
            member(5, "Twin"), member(6, "T win"));

    @Test
    void matchesDisplayNameWithoutSpacesIgnoringCase() {
        assertEquals(Set.of(2L), parser.findMentionedUserIds("thanks @adalovelace!", team));
        assertEquals(Set.of(3L), parser.findMentionedUserIds("@JOSÉNÚÑEZ can you look?", team));
    }

    @Test
    void longestNameWinsAndNamesMustEndAtAWordBoundary() {
        assertEquals(Set.of(2L), parser.findMentionedUserIds("@AdaLovelace", team));
        assertEquals(Set.of(1L), parser.findMentionedUserIds("@Ada, @Adam and @Lenape", team));
    }

    @Test
    void emailsAndUnknownNamesAreNotMentions() {
        assertTrue(parser.findMentionedUserIds("mail lena@usc.edu or @nobody or @ alone", team).isEmpty());
        assertTrue(parser.findMentionedUserIds("no mentions here", team).isEmpty());
        assertTrue(parser.findMentionedUserIds(null, team).isEmpty());
        assertTrue(parser.findMentionedUserIds("@Lena", List.of()).isEmpty());
    }

    @Test
    void eachUserAppearsOnceAndIdenticalKeysMentionBoth() {
        assertEquals(List.of(4L), List.copyOf(parser.findMentionedUserIds("@Lena @lena @LENA", team)));
        assertEquals(Set.of(5L, 6L), parser.findMentionedUserIds("(@twin)", team));
    }

    private static Membership member(long userId, String name) {
        return new Membership(userId, 1, userId, name, TeamRole.MEMBER, Instant.EPOCH, 1);
    }
}
