package chatapp;

import javafx.scene.paint.Color;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class Models {

    private static final DateTimeFormatter FMT_12 = DateTimeFormatter.ofPattern("h:mm a");
    private static final DateTimeFormatter FMT_24 = DateTimeFormatter.ofPattern("HH:mm");

    public static String formatTime(long epochMillis, boolean use24Hour) {
        LocalTime t = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalTime();
        return t.format(use24Hour ? FMT_24 : FMT_12);
    }

    public static class UserProfile {
        public String firstName;
        public String lastName;
        public String email;
        public String phone;
        public String username;
        public String country;
        public String bio;
        public String avatarPath;
        public Color avatarColor;
        public boolean verified;

        public UserProfile(String firstName, String lastName, String email, String phone,
                           String username, String country, String bio, String avatarPath,
                           Color avatarColor, boolean verified) {
            this.firstName = firstName;
            this.lastName = lastName;
            this.email = email;
            this.phone = phone;
            this.username = username;
            this.country = country;
            this.bio = bio;
            this.avatarPath = avatarPath;
            this.avatarColor = avatarColor;
            this.verified = verified;
        }

        public String getFullName() {
            String full = (firstName + " " + lastName).trim();
            return full.isEmpty() ? username : full;
        }

        public String getInitials() {
            String f = firstName != null && !firstName.isEmpty() ? firstName.substring(0, 1).toUpperCase() : "";
            String l = lastName != null && !lastName.isEmpty() ? lastName.substring(0, 1).toUpperCase() : "";
            String res = (f + l).trim();
            if (res.isEmpty() && username != null && !username.isEmpty()) {
                return username.replace("@", "").substring(0, 1).toUpperCase();
            }
            return res.isEmpty() ? "W" : res;
        }
    }

    public static class Contact {
        public String id; // email
        public String firstName;
        public String lastName;
        public String mainPhone;
        public String homePhone;
        public String country;
        public String bio;
        public String username;
        public String avatarPath;
        public String status;
        public boolean online;
        public boolean typing;
        public boolean notificationsEnabled;
        public boolean blocked;
        public int groupsInCommon;
        public Color avatarColor;

        public Contact(String id, String firstName, String lastName, String mainPhone, String homePhone,
                       String country, String bio, String username, String avatarPath,
                       String status, boolean online, int groupsInCommon, Color avatarColor) {
            this.id = id;
            this.firstName = firstName;
            this.lastName = lastName;
            this.mainPhone = mainPhone;
            this.homePhone = homePhone;
            this.country = country;
            this.bio = bio;
            this.username = username;
            this.avatarPath = avatarPath;
            this.status = status;
            this.online = online;
            this.typing = false;
            this.notificationsEnabled = true;
            this.blocked = false;
            this.groupsInCommon = groupsInCommon;
            this.avatarColor = avatarColor;
        }

        public String getFullName() {
            String full = (firstName + " " + lastName).trim();
            return full.isEmpty() ? username : full;
        }

        public String getInitials() {
            String f = firstName != null && !firstName.isEmpty() ? firstName.substring(0, 1).toUpperCase() : "";
            String l = lastName != null && !lastName.isEmpty() ? lastName.substring(0, 1).toUpperCase() : "";
            String res = (f + l).trim();
            if (res.isEmpty() && username != null && !username.isEmpty()) {
                return username.replace("@", "").substring(0, 1).toUpperCase();
            }
            return res.isEmpty() ? "W" : res;
        }
    }

    public static class Message {
        public String text;
        public long timestamp;
        public boolean outgoing;
        public boolean read;
        public String mediaType; // null, IMAGE, VIDEO, FILE
        public String attachmentName;
        public String attachmentSize;
        public String attachmentPath;
        public Color attachmentThumbColor;

        public Message(String text, long timestamp, boolean outgoing, boolean read) {
            this.text = text;
            this.timestamp = timestamp;
            this.outgoing = outgoing;
            this.read = read;
        }

        public static Message media(String mediaType, String fileName, String fileSize, String filePath,
                                    long timestamp, boolean outgoing, Color thumbColor) {
            Message m = new Message("", timestamp, outgoing, true);
            m.mediaType = mediaType;
            m.attachmentName = fileName;
            m.attachmentSize = fileSize;
            m.attachmentPath = filePath;
            m.attachmentThumbColor = thumbColor;
            return m;
        }
    }

    public static class ChatThread {
        public Contact contact;
        public List<Message> messages = new ArrayList<>();
        public int unreadCount;

        public ChatThread(Contact contact, int unreadCount, List<Message> initialMessages) {
            this.contact = contact;
            this.unreadCount = unreadCount;
            this.messages.addAll(initialMessages);
        }

        public String getLastMessagePreview() {
            if (contact.typing) return "typing...";
            if (messages.isEmpty()) return "No messages yet";
            Message last = messages.get(messages.size() - 1);
            if (last.attachmentName != null) {
                return "File \u2022 " + last.attachmentName;
            }
            return last.text;
        }

        public String getLastTime(boolean use24Hour) {
            if (messages.isEmpty()) return "";
            return formatTime(messages.get(messages.size() - 1).timestamp, use24Hour);
        }
    }
}
