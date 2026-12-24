# Cubism Planet Map

A Minecraft **26.4.1 (Fabric)** client-side map mod built specifically for [**Cubism**](https://github.com/CoolpickB/Cubism)'s six-sided cube planet worlds.

## Features
- **Top-Down 2D & 3D Cube Planet View (`M`):** Opens in a top-down 2D view or lets you click-and-drag to freely rotate the 3D cube planet and inspect all 6 faces (`UP`, `EAST`, `DOWN`, `WEST`, `SOUTH`, `NORTH`).
- **Saved Camera Pose:** Remembers your planet rotation, zoom, pan, and Day/Night setting when you close and reopen the map (`Center Player` / `R` snaps back to your current face).
- **Accurate Terrain & Relief Shading:** Samples surface block colors with biome grass/foliage/water tinting, translucent water depth over the seafloor, and NW slope shading, cached per world and dimension.
- **Waypoints & Right-Click Context Menu:**
  - Right-click any face to **Make Waypoint**, **Copy Location** (exact Cubism 3D coordinates), or **Teleport Here** (when OP'd).
  - Click any waypoint pin to rename, recolor, edit coordinates/face, or delete it.
- **Day/Night Terminator Overlay:** Toggleable button showing the live sunlight, twilight terminator, and night side across all 6 faces along with the orbiting 3D Sun and Moon.

## Building
Requires **Java 25**.
```bash
./gradlew build
```
The compiled mod JAR is output to `build/libs/cubism-map-1.0.0.jar`.
