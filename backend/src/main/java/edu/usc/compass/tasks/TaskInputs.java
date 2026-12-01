package edu.usc.compass.tasks;

import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Validator;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.dao.TaskDao.SprintRef;
import edu.usc.compass.tasks.model.EffortLevel;
import edu.usc.compass.tasks.model.TaskModels.SuggestionStatus;
import edu.usc.compass.tasks.model.TaskModels.Task;

import java.sql.Connection;

/** Validation and small formatting rules shared by TaskService and SuggestionService. Owner: Adam. */
final class TaskInputs {

    static final int TITLE_MAX = 200;
    static final int DESCRIPTION_MAX = 5_000;
    static final String BACKLOG = "Backlog";

    private TaskInputs() {
    }

    /** Title required (max 200), description optional (max 5000), effort required. Throws one 400 with every error. */
    static void validate(String title, String description, EffortLevel effort) {
        new Validator()
                .required("title", title)
                .maxLength("title", title == null ? null : title.trim(), TITLE_MAX)
                .maxLength("description", description == null ? null : description.trim(), DESCRIPTION_MAX)
                .required("effort", effort)
                .throwIfInvalid();
    }

    /** Trimmed; blank becomes null. */
    static String clean(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** null (backlog) is always fine; otherwise the sprint must belong to the project and not be completed. */
    static SprintRef requireSprint(TaskDao taskDao, Connection c, long projectId, Long sprintId) {
        if (sprintId == null) {
            return null;
        }
        SprintRef sprint = taskDao.findSprint(c, sprintId)
                .filter(s -> s.projectId() == projectId)
                .orElseThrow(() -> ApiException.validation("sprintId", "Choose a sprint from this project."));
        if (sprint.isCompleted()) {
            throw ApiException.validation("sprintId", "That sprint is already completed. Choose another one.");
        }
        return sprint;
    }

    static String sprintName(TaskDao taskDao, Connection c, Long sprintId) {
        if (sprintId == null) {
            return BACKLOG;
        }
        return taskDao.findSprint(c, sprintId).map(SprintRef::name).orElse("Sprint " + sprintId);
    }

    /** A pending or rejected suggestion is not a task yet. */
    static boolean isBoardTask(Task task) {
        return task.suggestionStatus() == null || task.suggestionStatus() == SuggestionStatus.APPROVED;
    }

    static String quoted(String title) {
        return "“" + title + "”";
    }

    /** Keeps activity values readable in the history list. */
    static String preview(String text, int max) {
        if (text == null) {
            return null;
        }
        String oneLine = text.strip().replaceAll("\\s+", " ");
        if (oneLine.codePointCount(0, oneLine.length()) <= max) {
            return oneLine;
        }
        int end = oneLine.offsetByCodePoints(0, max - 1);
        return oneLine.substring(0, end) + "…";
    }
}
