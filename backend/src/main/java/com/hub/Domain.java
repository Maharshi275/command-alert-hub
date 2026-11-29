package com.hub;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.time.Instant;

/** Entities. Lifecycle of a Cmd: QUEUED -> DELIVERED -> RUNNING -> SUCCESS | FAILED */
public class Domain {

    @Entity @Table(name = "hub_device")
    public static class Device {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public String name;
        @JsonIgnore @Column(unique = true) public String token;
        public String allowedCommands = "";          // CSV whitelist, owned by the hub
        public boolean online;
        public String mac;                           // for Wake-on-LAN
        public Instant lastSeen;
        @Column(length = 1000) public String lastStats;
    }

    @Entity @Table(name = "hub_command")
    public static class Cmd {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long deviceId;
        public String name;
        public String status = "QUEUED";
        @Column(length = 4000) public String output;
        public String requestedBy;                   // audit: who triggered it
        public Instant queuedAt, deliveredAt, startedAt, finishedAt;
    }

    @Entity @Table(name = "hub_event")
    public static class Event {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long deviceId;
        public String severity;                      // INFO | WARN | ERROR
        @Column(length = 1000) public String message;
        public Instant createdAt;
    }

    @Entity @Table(name = "hub_user")
    public static class User {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        @Column(unique = true) public String username;
        @JsonIgnore public String passwordHash;
        public String role;   
        @JsonIgnore public String sessionId;         // the one active login for this user                       // ADMIN | OPERATOR | VIEWER
    }

    @Entity @Table(name = "hub_cmddef")
    public static class CmdDef {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY) public Long id;
        public Long deviceId;
        public String name;
        @Column(length = 500) public String description;
        @Column(length = 2000) public String script;           // the real command
        @Column(length = 2000) public String expectedOutput;   // example shown before running
        public boolean viewerVisible = true;
        public boolean operatorCanRun = true;
    }
}
