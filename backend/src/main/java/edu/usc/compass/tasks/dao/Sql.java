package edu.usc.compass.tasks.dao;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Small JDBC helpers for the task DAOs so each query stays short and SQLExceptions become unchecked
 * (the DAO signatures do not declare them). Database.inTransaction still rolls back on these.
 * Owner: Adam.
 */
final class Sql {

    private Sql() {
    }

    @FunctionalInterface
    interface Mapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    static <T> List<T> list(Connection c, String sql, List<?> params, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                List<T> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(mapper.map(rs));
                }
                return out;
            }
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    static <T> Optional<T> one(Connection c, String sql, List<?> params, Mapper<T> mapper) {
        List<T> rows = list(c, sql, params, mapper);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    static long count(Connection c, String sql, List<?> params) {
        return one(c, sql, params, rs -> rs.getLong(1)).orElse(0L);
    }

    /** Runs INSERT/UPDATE/DELETE and returns the number of rows changed. */
    static int update(Connection c, String sql, List<?> params) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    /** INSERT ... RETURNING id. */
    static long insertReturningId(Connection c, String sql, List<?> params) {
        return one(c, sql, params, rs -> rs.getLong(1))
                .orElseThrow(() -> new IllegalStateException("INSERT returned no id"));
    }

    /** A bigint[] parameter for "= ANY(?)". */
    static Object longArray(Connection c, List<Long> values) {
        try {
            return c.createArrayOf("bigint", values.toArray());
        } catch (SQLException e) {
            throw wrap(e);
        }
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    static LocalDate date(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDate.class);
    }

    static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    /** Escapes % and _ so user search text matches literally in ILIKE ... ESCAPE '\'. */
    static String likePattern(String text) {
        String escaped = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    static IllegalStateException wrap(SQLException e) {
        return new IllegalStateException("Database error", e);
    }

    private static void bind(PreparedStatement ps, List<?> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object value = params.get(i);
            int index = i + 1;
            if (value == null) {
                ps.setNull(index, Types.NULL);
            } else if (value instanceof Enum<?> e) {
                ps.setString(index, e.name());
            } else if (value instanceof Instant instant) {
                ps.setObject(index, OffsetDateTime.ofInstant(instant, java.time.ZoneOffset.UTC));
            } else if (value instanceof java.sql.Array array) {
                ps.setArray(index, array);
            } else if (value instanceof BigDecimal decimal) {
                ps.setBigDecimal(index, decimal);
            } else {
                ps.setObject(index, value);
            }
        }
    }
}
