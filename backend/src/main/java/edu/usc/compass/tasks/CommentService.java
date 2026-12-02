package edu.usc.compass.tasks;

import edu.usc.compass.auth.Permission;
import edu.usc.compass.auth.PermissionService;
import edu.usc.compass.auth.model.AuthContext;
import edu.usc.compass.common.ApiException;
import edu.usc.compass.common.Page;
import edu.usc.compass.common.PageRequest;
import edu.usc.compass.common.Validator;
import edu.usc.compass.common.db.Database;
import edu.usc.compass.notifications.NotificationService;
import edu.usc.compass.notifications.model.NotificationModels.NotificationRequest;
import edu.usc.compass.notifications.model.NotificationModels.NotificationType;
import edu.usc.compass.projects.ProjectService;
import edu.usc.compass.tasks.TaskDtos.AddCommentRequest;
import edu.usc.compass.tasks.dao.CommentDao;
import edu.usc.compass.tasks.dao.TaskDao;
import edu.usc.compass.tasks.model.TaskModels.Comment;
import edu.usc.compass.tasks.model.TaskModels.Task;
import edu.usc.compass.teams.dao.MembershipDao;

import java.util.List;

/** Task comments with @mentions. Owner: Adam. Tests: Stress 3, 17, 18. */
public class CommentService {

    static final int COMMENT_MAX = 2_000;
    private static final int MENTION_PREVIEW = 140;

    private final Database db;
    private final CommentDao commentDao;
    private final TaskDao taskDao;
    private final MembershipDao membershipDao;
    private final ProjectService projects;
    private final PermissionService permissions;
    private final MentionParser mentionParser;
    private final NotificationService notifications;

    public CommentService(Database db, CommentDao commentDao, TaskDao taskDao, MembershipDao membershipDao,
                          ProjectService projects, PermissionService permissions, MentionParser mentionParser,
                          NotificationService notifications) {
        this.db = db;
        this.commentDao = commentDao;
        this.taskDao = taskDao;
        this.membershipDao = membershipDao;
        this.projects = projects;
        this.permissions = permissions;
        this.mentionParser = mentionParser;
        this.notifications = notifications;
    }

    /** GET /api/tasks/{taskId}/comments. Team member. Oldest first, paged. */
    public Page<Comment> list(AuthContext ctx, long taskId, PageRequest page) {
        return db.withConnection(c -> {
            long projectId = taskDao.findProjectId(c, taskId);
            projects.requirePermission(c, ctx, projectId, Permission.VIEW_WORKSPACE);
            return Page.of(commentDao.findByTask(c, taskId, page), page, commentDao.countByTask(c, taskId));
        });
    }

    /**
     * POST /api/tasks/{taskId}/comments. Team member. Text required, max 2000 characters (emoji count as 1).
     * Parse @mentions and send exactly one MENTION notification per mentioned member.
     */
    public Comment add(AuthContext ctx, long taskId, AddCommentRequest req) {
        String text = req == null || req.commentText() == null ? null : req.commentText().strip();
        return db.inTransaction(c -> {
            long projectId = taskDao.findProjectId(c, taskId);
            long teamId = projects.requirePermission(c, ctx, projectId, Permission.COMMENT_ON_TASKS);
            new Validator()
                    .required("commentText", text)
                    .maxLength("commentText", text, COMMENT_MAX)
                    .throwIfInvalid();
            Task task = taskDao.findById(c, taskId).orElseThrow(ApiException::notFound);

            long commentId = commentDao.insert(c, taskId, ctx.userId(), text);

            // One notification per mentioned member, never to the author; NotificationService also de-duplicates.
            List<Long> mentioned = mentionParser.findMentionedUserIds(text, membershipDao.findByTeam(c, teamId))
                    .stream().filter(id -> id != ctx.userId()).sorted().toList();
            if (!mentioned.isEmpty()) {
                notifications.notify(c, new NotificationRequest(mentioned, NotificationType.MENTION, projectId, taskId,
                        ctx.displayName() + " mentioned you on " + TaskInputs.quoted(task.title()) + ": "
                                + TaskInputs.preview(text, MENTION_PREVIEW), true));
            }
            return commentDao.findById(c, commentId).orElseThrow(ApiException::notFound);
        });
    }
}
