package edu.usc.compass.teams;

import edu.usc.compass.common.AppConfig;
import edu.usc.compass.common.db.Database;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Connection setup exclusively for the disposable test database. */
final class TestDatabase {

    private TestDatabase() {
    }

    static Database open() {
        String url = System.getenv("COMPASS_TEST_DB_URL");
        String user = System.getenv("COMPASS_TEST_DB_USER");
        String password = System.getenv("COMPASS_TEST_DB_PASSWORD");

        boolean configured = url != null && !url.isBlank()
                && user != null && !user.isBlank()
                && password != null && !password.isBlank();

        if ("true".equalsIgnoreCase(System.getenv("GITHUB_ACTIONS"))) {
            assertTrue(
                    configured,
                    "CI must provide all COMPASS_TEST_DB_* variables."
            );
        } else {
            assumeTrue(
                    configured,
                    "Database test skipped: configure COMPASS_TEST_DB_* locally."
            );
        }

        // Reject remote databases and unexpected connection options.
        assertTrue(
                url.startsWith("jdbc:postgresql://"),
                "Tests require a PostgreSQL JDBC URL."
        );

        URI uri = URI.create(url.substring("jdbc:".length()));

        assertTrue(
                "localhost".equals(uri.getHost())
                        || "127.0.0.1".equals(uri.getHost()),
                "Database tests may only connect to localhost."
        );

        assertEquals("/compass_test", uri.getPath());
        assertEquals(null, uri.getRawQuery());
        assertEquals(null, uri.getRawFragment());
        assertEquals(null, uri.getRawUserInfo());
        assertEquals("compass_test", user);

        String jdbcUrl = url
                + "?user=" + encode(user)
                + "&password=" + encode(password);

        // Explicitly supply test configuration, not the process's
        // production/development SUPABASE_DB_URL.
        AppConfig config = AppConfig.from(Map.of(
                "SUPABASE_DB_URL", jdbcUrl,
                "COMPASS_JOBS_ENABLED", "false"
        ));

        return Database.fromConfig(config);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
