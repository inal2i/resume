package dev.inal.resume.api;

public record BookRequest(String date, String time, Integer durationMinutes,
                          String name, String email, String topic, String description) {}
