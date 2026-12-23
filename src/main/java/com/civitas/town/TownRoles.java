package com.civitas.town;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * R107 town permission roles. Founder UUID is the mayor. {@link Member.Role#OFFICIAL}
 * is the existing officer role already stored on {@link Member}. Members persist
 * through the town member list; visitors are everyone else.
 */
public final class TownRoles {
    public enum Kind {
        MAYOR,
        OFFICER,
        MEMBER,
        VISITOR
    }

    private TownRoles() {
    }

    public static Kind of(Town town, UUID actor) {
        if (town == null || actor == null) {
            return Kind.VISITOR;
        }
        if (isMayor(town, actor)) {
            return Kind.MAYOR;
        }
        Member member = town.members.get(actor);
        if (member == null) {
            return Kind.VISITOR;
        }
        if (member.role == Member.Role.OFFICIAL) {
            return Kind.OFFICER;
        }
        return Kind.MEMBER;
    }

    public static boolean isMayor(Town town, UUID actor) {
        return town != null && actor != null && town.founder != null && town.founder.equals(actor);
    }

    public static boolean isOfficer(Town town, UUID actor) {
        return of(town, actor) == Kind.OFFICER;
    }

    public static boolean isManager(Town town, UUID actor) {
        Kind kind = of(town, actor);
        return kind == Kind.MAYOR || kind == Kind.OFFICER;
    }

    public static boolean isMember(Town town, UUID actor) {
        return town != null && actor != null && town.members.containsKey(actor);
    }

    public static boolean canView(Town town, UUID actor) {
        return isMember(town, actor);
    }

    public static String display(Kind kind) {
        if (kind == null) {
            return "访客";
        }
        return switch (kind) {
            case MAYOR -> "镇长";
            case OFFICER -> "官员";
            case MEMBER -> "市民";
            case VISITOR -> "访客";
        };
    }

    public static List<Member> officers(Town town) {
        List<Member> list = new ArrayList<>();
        if (town == null) {
            return list;
        }
        for (Member member : town.members.values()) {
            if (member != null && member.role == Member.Role.OFFICIAL && !isMayor(town, member.playerId)) {
                list.add(member);
            }
        }
        return list;
    }

    public static Member findMember(Town town, String raw) {
        if (town == null || raw == null || raw.isBlank()) {
            return null;
        }
        String key = raw.trim();
        try {
            UUID id = UUID.fromString(key);
            return town.members.get(id);
        } catch (IllegalArgumentException ignored) {
        }
        Member found = null;
        for (Member member : town.members.values()) {
            if (member != null && member.name != null && member.name.equalsIgnoreCase(key)) {
                if (found != null) {
                    return null;
                }
                found = member;
            }
        }
        return found;
    }

    public static Outcome appointOfficer(Town town, UUID actor, String target, long tick) {
        if (town == null) {
            return Outcome.reject("城镇不存在。");
        }
        if (!isMayor(town, actor)) {
            return Outcome.reject("只有镇长可以任命官员。");
        }
        if (target == null || target.isBlank()) {
            return Outcome.reject("请指定要任命的成员。");
        }
        Member member = findMember(town, target);
        if (member == null) {
            boolean knownName = false;
            for (Member candidate : town.members.values()) {
                if (candidate != null && candidate.name != null && candidate.name.equalsIgnoreCase(target.trim())) {
                    knownName = true;
                    break;
                }
            }
            if (knownName) {
                return Outcome.reject("成员名字不唯一：" + target);
            }
            return Outcome.reject("找不到成员：" + target);
        }
        if (isMayor(town, member.playerId) || member.role == Member.Role.FOUNDER) {
            return Outcome.reject("不能把镇长任命为官员。");
        }
        if (member.role == Member.Role.OFFICIAL) {
            return Outcome.reject(member.name + " 已经是官员。");
        }
        member.role = Member.Role.OFFICIAL;
        return Outcome.changed("已任命 " + member.name + " 为官员。",
                "任命官员 " + member.name, "officer:add:" + member.playerId + ":" + tick);
    }

    public static Outcome removeOfficer(Town town, UUID actor, String target, long tick) {
        if (town == null) {
            return Outcome.reject("城镇不存在。");
        }
        if (!isMayor(town, actor)) {
            return Outcome.reject("只有镇长可以罢免官员。");
        }
        if (target == null || target.isBlank()) {
            return Outcome.reject("请指定要罢免的官员。");
        }
        Member member = findMember(town, target);
        if (member == null) {
            return Outcome.reject("找不到成员：" + target);
        }
        if (member.role != Member.Role.OFFICIAL) {
            return Outcome.reject(member.name + " 不是官员。");
        }
        member.role = Member.Role.CITIZEN;
        return Outcome.changed("已罢免官员 " + member.name + "。",
                "罢免官员 " + member.name, "officer:remove:" + member.playerId + ":" + tick);
    }

    public static final class Outcome {
        public final boolean ok;
        public final boolean changed;
        public final String message;
        public final String chronicleText;
        public final String chronicleKey;

        private Outcome(boolean ok, boolean changed, String message, String chronicleText, String chronicleKey) {
            this.ok = ok;
            this.changed = changed;
            this.message = message;
            this.chronicleText = chronicleText;
            this.chronicleKey = chronicleKey;
        }

        static Outcome reject(String message) {
            return new Outcome(false, false, message, null, null);
        }

        static Outcome changed(String message, String chronicleText, String chronicleKey) {
            return new Outcome(true, true, message, chronicleText, chronicleKey);
        }
    }
}
