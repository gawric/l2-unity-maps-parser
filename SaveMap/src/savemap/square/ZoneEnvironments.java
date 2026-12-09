package savemap.square;

/** Authored ZoneInfo lighting/fog and the world BSP used to locate the camera. */
public final class ZoneEnvironments implements Part {
    @Override
    public Manifest write(Job job) throws Exception {
        savemap.BspLightmap.exportZones(job.map, job.out);
        return new Manifest("zoneEnvironments", "zone-environments.json");
    }
}
