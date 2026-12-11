package com.cargoshare;

import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.bson.types.ObjectId;
import java.util.Arrays;
import static com.mongodb.client.model.Filters.*;
import static com.mongodb.client.model.Updates.*;

public class RecoverAdmin {
    public static void main(String[] args) {
        try {
            recover();
        } catch (Exception error) {
            System.err.println("Recovery did not report success. Check the database and backup before retrying.");
            System.exit(1);
        }
    }

    private static void recover() {
        // Direct connection prevents following replica-set hosts off this machine.
        try (var client = MongoClients.create("mongodb://127.0.0.1:27017/?directConnection=true&replicaSet=rs0");
             var session = client.startSession()) {
            var db = client.getDatabase("cargoshare");
            var users = db.getCollection("user_accounts");
            var admins = users.find(eq("role", "ADMIN")).limit(2).into(new java.util.ArrayList<>());
            if (admins.size() != 1) {
                System.out.println("Expected exactly one ADMIN. Found " + (admins.isEmpty() ? "none." : "multiple."));
                return;
            }
            var original = admins.getFirst();
            var id = original.get("_id");
            var console = System.console();
            if (console == null) throw new IllegalStateException();
            console.printf("Recover the existing ADMIN in local cargoshare (ID %s).%n", id);
            String email = AuthService.normalizeEmail(console.readLine("New unused email: "));
            if (!Boolean.TRUE.equals(original.get("approved")) || users.countDocuments(eq("email", email)) != 0) {
                System.err.println("Recovery requires an approved admin and an unused email.");
                return;
            }
            char[] password = console.readPassword("New password: ");
            char[] confirm = console.readPassword("Confirm password: ");
            String hash;
            try {
                if (!Arrays.equals(password, confirm)) {
                    System.err.println("Passwords differ.");
                    return;
                }
                String value = new String(password);
                AuthService.validateNewPassword(value);
                hash = new AuthConfiguration().passwordEncoder().encode(value);
            } finally {
                Arrays.fill(password, '\0');
                Arrays.fill(confirm, '\0');
            }
            ObjectId backupId = new ObjectId();
            session.withTransaction(() -> {
                var current = users.find(session, eq("_id", id)).first();
                if (!original.equals(current) || users.countDocuments(session, eq("email", email)) != 0)
                    throw new IllegalStateException();
                db.getCollection("admin_recovery_backups").insertOne(session,
                        new Document("_id", backupId).append("account", current));
                if (users.updateOne(session, eq("_id", id), combine(set("email", email),
                        set("passwordHash", hash))).getModifiedCount() != 1) throw new IllegalStateException();
                db.getCollection("auth_sessions").deleteMany(session, eq("userId", id));
                return true;
            });
            console.printf("Credentials updated. Backup in admin_recovery_backups, ID %s.%n", backupId);
        }
    }
}
