package chatapp;

import javafx.scene.paint.Color;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Models {

    public enum DeliveryStatus {
        SENT, DELIVERED, READ
    }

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
        public boolean twoFactorEnabled;
        public boolean hidePhone;

        public UserProfile(String firstName, String lastName, String email, String phone,
                           String username, String country, String bio, String avatarPath,
                           Color avatarColor, boolean verified) {
            this(firstName, lastName, email, phone, username, country, bio, avatarPath, avatarColor, verified, true, false);
        }

        public UserProfile(String firstName, String lastName, String email, String phone,
                           String username, String country, String bio, String avatarPath,
                           Color avatarColor, boolean verified, boolean twoFactorEnabled, boolean hidePhone) {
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
            this.twoFactorEnabled = twoFactorEnabled;
            this.hidePhone = hidePhone;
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
        public String id; // email or "group:<id>"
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
        public boolean hidePhone;
        public boolean isGroup;
        public List<String> groupMembers = new ArrayList<>();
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
            this.hidePhone = false;
            this.isGroup = false;
            this.groupsInCommon = groupsInCommon;
            this.avatarColor = avatarColor;
        }

        public static Contact group(String groupId, String name, List<String> members) {
            Contact g = new Contact("group:" + groupId, name, "", "", "", "", "Group Chat",
                members.size() + " members", "", members.size() + " members", true, 0, Color.web("#6415D5"));
            g.isGroup = true;
            g.groupMembers.addAll(members);
            return g;
        }

        public String getVisiblePhone() {
            if (hidePhone || mainPhone == null || mainPhone.isBlank()) return "Hidden";
            return mainPhone;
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

        @Override
        public String toString() {
            if (isGroup) return getFullName();
            String uname = username == null ? "" : username.replace("@", "").trim();
            return uname.isEmpty() ? getFullName() : getFullName() + " (" + uname + ")";
        }
    }

    public static class Message {
        public String msgId;
        public String senderName;
        public String text;
        public long timestamp;
        public boolean outgoing;
        public DeliveryStatus status;
        public boolean isPrivate;
        public String mediaType; // null, IMAGE, VIDEO, AUDIO, DOC, FILE
        public String attachmentName;
        public String attachmentSize;
        public String attachmentPath;
        public Color attachmentThumbColor;

        public Message(String text, long timestamp, boolean outgoing, DeliveryStatus status) {
            this.msgId = UUID.randomUUID().toString().substring(0, 12);
            this.text = text;
            this.timestamp = timestamp;
            this.outgoing = outgoing;
            this.status = status;
        }

        public Message(String msgId, String text, long timestamp, boolean outgoing, DeliveryStatus status) {
            this.msgId = (msgId == null || msgId.isBlank()) ? UUID.randomUUID().toString().substring(0, 12) : msgId;
            this.text = text;
            this.timestamp = timestamp;
            this.outgoing = outgoing;
            this.status = status;
        }

        public static Message media(String msgId, String mediaType, String fileName, String fileSize, String filePath,
                                    long timestamp, boolean outgoing, DeliveryStatus status, Color thumbColor) {
            Message m = new Message(msgId, "", timestamp, outgoing, status);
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
        public boolean privateMode;
        public String pinnedMsgId;
        public String pinnedPreview;

        public ChatThread(Contact contact, int unreadCount, List<Message> initialMessages) {
            this.contact = contact;
            this.unreadCount = unreadCount;
            this.messages.addAll(initialMessages);
        }

        public String getLastMessagePreview() {
            if (contact.typing) return "typing...";
            if (privateMode) return "\uD83D\uDD12 Private Chat";
            if (messages.isEmpty()) return "No messages yet";
            Message last = messages.get(messages.size() - 1);
            if (last.attachmentName != null) {
                return (last.mediaType != null ? last.mediaType : "File") + " \u2022 " + last.attachmentName;
            }
            return last.text;
        }

        public String getLastTime(boolean use24Hour) {
            if (messages.isEmpty()) return "";
            return formatTime(messages.get(messages.size() - 1).timestamp, use24Hour);
        }
    }
}
