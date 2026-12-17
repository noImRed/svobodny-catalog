package ru.svobodny.catalog.data;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One catalog selection (a "shelf") with its apps. */
public final class Shelf {
    public String title = "Подборка";
    public String subtitle = "";
    public boolean rail;
    public final List<JSONObject> apps = new ArrayList<>();
}
