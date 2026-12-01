package edu.usc.compass.tasks;

import edu.usc.compass.teams.model.TeamModels.Membership;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Finds @mentions in comment text on the server. Owner: Adam. Tests: Stress 3.
 *
 * <p>The rule: a mention is {@code @} followed by a team member's display name with all whitespace removed,
 * compared case-insensitively. "Alex Smith" is mentioned by {@code @AlexSmith} or {@code @alexsmith}; "Lena" by
 * {@code @Lena}.
 * <ul>
 *   <li>The {@code @} must not follow a letter or digit, so email addresses (alex@usc.edu) are not mentions.</li>
 *   <li>The name must end at a non-letter/non-digit (or the end of the text): {@code @Lena,} matches Lena but
 *       {@code @Lenape} does not.</li>
 *   <li>When names overlap the longest match wins: {@code @AdaLovelace} mentions "Ada Lovelace", not "Ada".</li>
 *   <li>Members whose names normalize to the same text are all mentioned (the text can't tell them apart).</li>
 *   <li>Unknown names are ignored, and each user appears at most once however often they are mentioned.</li>
 * </ul>
 */
public class MentionParser {

    /**
     * Returns the user ids of team members mentioned as @DisplayName (decide and document the exact rule,
     * e.g. @ followed by a display name with spaces removed, case-insensitive). Unknown names are ignored;
     * each user appears at most once.
     */
    public Set<Long> findMentionedUserIds(String commentText, List<Membership> teamMembers) {
        Set<Long> mentioned = new LinkedHashSet<>();
        if (commentText == null || commentText.indexOf('@') < 0 || teamMembers == null || teamMembers.isEmpty()) {
            return mentioned;
        }

        Map<String, Set<Long>> usersByKey = new HashMap<>();
        for (Membership member : teamMembers) {
            String key = normalize(member.displayName());
            if (!key.isEmpty()) {
                usersByKey.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(member.userId());
            }
        }

        String text = commentText.toLowerCase(Locale.ROOT);
        for (int at = text.indexOf('@'); at >= 0; at = text.indexOf('@', at + 1)) {
            if (at > 0 && Character.isLetterOrDigit(text.codePointBefore(at))) {
                continue;
            }
            String rest = text.substring(at + 1);
            String best = null;
            for (String key : usersByKey.keySet()) {
                if (rest.startsWith(key) && endsAtBoundary(rest, key.length())
                        && (best == null || key.length() > best.length())) {
                    best = key;
                }
            }
            if (best != null) {
                mentioned.addAll(usersByKey.get(best));
            }
        }
        return mentioned;
    }

    /** Lower case with every kind of whitespace removed. */
    static String normalize(String displayName) {
        if (displayName == null) {
            return "";
        }
        return displayName.replaceAll("[\\s\\p{Z}]+", "").toLowerCase(Locale.ROOT);
    }

    private static boolean endsAtBoundary(String text, int index) {
        return index >= text.length() || !Character.isLetterOrDigit(text.codePointAt(index));
    }
}
