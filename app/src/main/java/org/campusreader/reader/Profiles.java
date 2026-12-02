package org.campusreader.reader;

import java.util.regex.Pattern;

/** Shared validation for reader profile identifiers. */
final class Profiles {
    private static final Pattern CAMPUS_PROFILE = Pattern.compile("campus:[a-f0-9]{64}");

    private Profiles() {}

    static boolean isCampus(String profile) {
        return profile != null && CAMPUS_PROFILE.matcher(profile).matches();
    }

    static boolean isValid(String profile) {
        return "local".equals(profile) || isCampus(profile);
    }

    static String requireValid(String profile) {
        if (!isValid(profile)) throw new IllegalArgumentException("Invalid profile");
        return profile;
    }

    static String requireCampus(String profile) {
        if (!isCampus(profile)) throw new IllegalArgumentException("Invalid profile");
        return profile;
    }
}
