# cinematic-check — author PiCore films offline

Checks a v3 film against the real world before anyone watches it (ADR 0131).

1. **World → numpy:** download the world's region files (`world/dimensions/minecraft/<world>/region/r.X.Z.mca`)
   into a folder, then run `python region_np.py <dir> x0 y0 z0 x1 y1 z1 world.npz`. `geo.py` and `slice.py`
   expect `spawn_r00.npz` (origin 0,40,0); edit the path at the top for another world.
2. **Film → poses:** compile `TourDump.java` against PiCore's `target/classes` plus
   `mvn dependency:build-classpath`. It must stay in package `org.illustro.picore.cinematic`. Then run
   `java ... TourDump film.yml poses.csv`. This uses the real engine, so the poses are exactly what plays.
3. **Check:** `python pathcheck.py poses.csv` reports clipping, walls right in front of the lens, speed and
   turn per chapter. A single fast or spin tick at a chapter boundary is the cut under black, which is fine.
4. **Look:** `python npz2schem.py world.npz x0 y0 z0 x1 y1 z1 hub.schem`, then make it a local job with
   `build_job_new from=hub.schem origin=x0,y0,z0`. Render poses with
   `BB3D_CAM="x,y,z,yaw,pitch" DevsDiary.exe --test-build3d <jobDir> <prefix> base`, which writes
   `<prefix>-cam.png`.
5. **Map:** `topmap.py` draws a top-down map with labelled points, for planning routes.

Minecraft pitch is positive when looking down, so a flyover's `tilt: 8` looks 8° down.
