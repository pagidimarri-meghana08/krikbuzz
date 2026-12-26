package com.krikbuzz.core;

import java.util.List;

/** Fictional squads. Index 0-10 is the batting order; the last five also bowl. */
public record Teams(String name, List<String> players) {
    public static final Teams HOME = new Teams("Mumbai Monsoons", List.of(
            "Aarav Rane", "Kabir Sethi", "Vivaan Iyer", "Ishaan Bose", "Rohan Kulkarni", "Dev Malhotra",
            "Arjun Nair", "Yash Thakur", "Neel Desai", "Sameer Khan", "Tanish Gill"));
    public static final Teams AWAY = new Teams("Chennai Comets", List.of(
            "Karthik Raman", "Aditya Menon", "Pranav Reddy", "Surya Pillai", "Harsh Vora", "Manav Joshi",
            "Imran Shaikh", "Nikhil Rao", "Varun Das", "Farhan Ali", "Om Prakash"));

    public static Teams batting(int innings) { return innings == 1 ? HOME : AWAY; }
    public static Teams bowling(int innings) { return innings == 1 ? AWAY : HOME; }
}
