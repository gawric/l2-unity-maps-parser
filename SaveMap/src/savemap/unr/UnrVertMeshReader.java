package savemap.unr;

import savemap.MapExport;
import savemap.MapPackage;
import savemap.PackageCrypt;
import savemap.PackageReader;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * High Elf UVertMesh reader for effect meshes which UModel cannot deserialize.
 * The layout follows Engine UVertMesh::Serialize and the verified CrumaTor reader.
 * PSK contains the first frame of the mesh-named animation sequence. Its points
 * are wedge-expanded, so Unity SV_VertexID directly addresses the VAT rows.
 */
public final class UnrVertMeshReader {
    private static final byte[] VAT_MAGIC = {'L', '2', 'V', 'M', 'F', 'R', 'M', '1'};
    private static final int PF_TWO_SIDED = 0x00000100;

    private UnrVertMeshReader() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                    "usage: UnrVertMeshReader <package.ukx> <objectName> <outDir>");
        }
        Path packagePath = args[0] == null ? null : Path.of(args[0]);
        String objectName = args[1];
        Path outDir = Path.of(args[2]);
        byte[] source = Files.readAllBytes(packagePath);
        PackageCrypt crypt = PackageCrypt.open(source, packagePath.getFileName().toString());
        MapPackage pkg = PackageReader.read(crypt.decode(source), packagePath.getFileName().toString());
        MapExport selected = null;
        for (MapExport export : pkg.exports) {
            if (objectName.equalsIgnoreCase(pkg.nameText(export.objectName))
                    && "VertMesh".equals(shortClass(export))) {
                selected = export;
                break;
            }
        }
        if (selected == null) {
            throw new IllegalArgumentException("VertMesh '" + objectName + "' not found in " + packagePath);
        }

        MeshData mesh = read(pkg, selected);
        Sequence sequence = mesh.findSequence(objectName);
        if (sequence == null) {
            List<String> available = new ArrayList<>();
            for (Sequence candidate : mesh.sequences) {
                available.add(candidate.name + "[" + candidate.startFrame + "+" + candidate.frameCount + "]");
            }
            throw new IllegalArgumentException("VertMesh '" + objectName
                    + "' has no mesh-named animation sequence; available=" + available);
        }
        if (sequence.frameCount <= 0 || !Float.isFinite(sequence.rate)) {
            throw new IllegalArgumentException("Invalid animation sequence " + sequence);
        }

        Path objectDir = outDir.resolve(pkg.sourceName.substring(0, pkg.sourceName.lastIndexOf('.')))
                .resolve("VertMesh");
        Files.createDirectories(objectDir);
        Path psk = objectDir.resolve(objectName + ".psk");
        Path vat = objectDir.resolve(objectName + ".frames.bin");
        Path props = objectDir.resolve(objectName + ".props.txt");
        Path metadata = objectDir.resolve(objectName + ".frames.json");
        writePsk(psk, mesh, sequence);
        writeVat(vat, mesh, sequence);
        Files.writeString(props, propsText(mesh), StandardCharsets.UTF_8);
        UnrJson.write(metadata, metadata(pkg, selected, mesh, sequence, objectName, vat));
        System.out.printf(Locale.US,
                "VERTMESH_EXPORT object=%s version=%d package=%d/%d vertices=%d wedges=%d faces=%d materials=%d " +
                        "storedFrames=%d sequence=%s start=%d frames=%d rate=%s scale=%s origin=%s rotation=%s psk=%s vat=%s%n",
                objectName, mesh.version, pkg.header.version, pkg.header.licensee,
                mesh.vertexCount, mesh.wedges.length, mesh.faces.length, mesh.materials.length,
                mesh.frameCount, sequence.name, sequence.startFrame, sequence.frameCount,
                Float.toString(sequence.rate), vectorText(mesh.scale), vectorText(mesh.origin),
                rotatorText(mesh.rotation), psk, vat);
    }

    private static MeshData read(MapPackage pkg, MapExport export) {
        UnrObjectProperties properties = UnrPropertyReader.read(pkg, export);
        if (!properties.complete) {
            throw new IllegalArgumentException("VertMesh properties are incomplete: " + properties.error);
        }
        UnrNative.Cursor in = new UnrNative.Cursor(export.body, properties.propEnd, export.body.length);
        // UPrimitive::Serialize: FBox (two vectors + byte IsValid), then FSphere.
        in.take(25 + 16);
        MeshData mesh = new MeshData();
        mesh.pkg = pkg;
        mesh.version = in.i32();
        mesh.vertexCount = in.i32();
        if (mesh.version < 2 || mesh.version == 6 || mesh.version > 7 || mesh.vertexCount <= 0) {
            throw malformed(export, "unsupported version/vertex count "
                    + mesh.version + "/" + mesh.vertexCount);
        }

        int positionCount = arrayCount(in, "positions", 0);
        int positionBytes = pkg.header.version >= 133 ? 12 : 4;
        in.requireCount(positionCount, positionBytes, 0, "positions");
        if (positionCount == 0 || positionCount % mesh.vertexCount != 0) {
            throw malformed(export, "position count " + positionCount
                    + " is not a positive multiple of " + mesh.vertexCount);
        }
        mesh.frameCount = positionCount / mesh.vertexCount;
        mesh.positions = new float[positionCount * 3];
        for (int i = 0; i < positionCount; i++) {
            if (pkg.header.version >= 133) {
                mesh.positions[i * 3] = f32(in);
                mesh.positions[i * 3 + 1] = f32(in);
                mesh.positions[i * 3 + 2] = f32(in);
            } else {
                int packed = in.i32();
                mesh.positions[i * 3] = (packed << 21) >> 21;
                mesh.positions[i * 3 + 1] = (packed << 10) >> 21;
                mesh.positions[i * 3 + 2] = packed >> 22;
            }
        }

        int textureCount = arrayCount(in, "textures", 0);
        mesh.textures = new int[textureCount];
        for (int i = 0; i < textureCount; i++) {
            mesh.textures[i] = in.compact();
        }
        mesh.scale = vector(in);
        mesh.origin = vector(in);
        mesh.rotation = new int[]{in.i32(), in.i32(), in.i32()};
        skipUInt16Array(in, "face levels");

        int faceCount = arrayCount(in, "faces", 8);
        mesh.faces = new Face[faceCount];
        for (int i = 0; i < faceCount; i++) {
            mesh.faces[i] = new Face(u16(in), u16(in), u16(in), u16(in));
        }
        skipUInt16Array(in, "collapse wedges");

        int wedgeCount = arrayCount(in, "wedges", 10);
        mesh.wedges = new Wedge[wedgeCount];
        for (int i = 0; i < wedgeCount; i++) {
            mesh.wedges[i] = new Wedge(u16(in), f32(in), f32(in));
        }
        int materialCount = arrayCount(in, "materials", 8);
        mesh.materials = new Material[materialCount];
        for (int i = 0; i < materialCount; i++) {
            mesh.materials[i] = new Material(in.i32(), in.i32());
        }
        validateTopology(export, mesh);
        readNativeTail(pkg, export, in, mesh);
        if (in.remaining() != 0) {
            throw malformed(export, in.remaining() + " bytes remain after bounding spheres at " + in.pos);
        }
        return mesh;
    }

    private static void readNativeTail(MapPackage pkg, MapExport export, UnrNative.Cursor in, MeshData mesh) {
        // ULodMesh native controls shared by High Elf VertMesh.
        require(in, 24, "LOD controls");
        in.take(24);
        if (mesh.version >= 3) {
            require(in, 4, "impostor presence");
            in.i32();
            in.compact();
            require(in, 52, "impostor properties");
            in.take(52);
        }
        if (mesh.version >= 4) {
            require(in, 4, "skin tessellation");
            in.i32();
        }
        if (mesh.version >= 5) {
            require(in, 4, "Lineage LOD v5 field");
            in.i32();
        }
        if (mesh.version >= 7) {
            require(in, 2, "version 7 LOD fields");
            in.take(2);
        }
        skipArray(in, "animation vertex stream", 32);
        require(in, 4, "animation vertex revision");
        in.i32();
        skipArray(in, "animation vertices", pkg.header.version >= 133 ? 12 : 4);
        skipArray(in, "frame keys", 4);
        mesh.sequences = readSequences(pkg, export, in, mesh.frameCount);
        skipArray(in, "normals", 4);
        require(in, 8, "vertex and frame counts");
        int storedVertexCount = in.i32();
        int storedFrameCount = in.i32();
        if (storedVertexCount != mesh.vertexCount || storedFrameCount != mesh.frameCount) {
            throw malformed(export, "stored vertex/frame counts " + storedVertexCount + "/" + storedFrameCount
                    + " differ from " + mesh.vertexCount + "/" + mesh.frameCount);
        }
        skipArray(in, "bounding boxes", 25);
        skipArray(in, "bounding spheres", pkg.header.version < 62 ? 12 : 16);
    }

    private static List<Sequence> readSequences(MapPackage pkg, MapExport export,
            UnrNative.Cursor in, int totalFrames) {
        int count = arrayCount(in, "animation sequences", 0);
        List<Sequence> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (pkg.header.version >= 115) {
                require(in, 4, "animation bookmark");
                in.i32();
            }
            String name = pkg.nameText(in.compact());
            int groupCount = arrayCount(in, "animation groups", 0);
            for (int group = 0; group < groupCount; group++) {
                in.compact();
            }
            require(in, 8, "animation frame range");
            int startFrame = in.i32();
            int sequenceFrames = in.i32();
            int notifyCount = arrayCount(in, "animation notifies", 0);
            for (int notify = 0; notify < notifyCount; notify++) {
                require(in, 4, "animation notify time");
                in.i32();
                in.compact();
                if (pkg.header.version >= 112) {
                    in.compact();
                }
                if (pkg.header.version > 130) {
                    require(in, 4, "animation notify text length");
                    int characters = in.i32();
                    if (characters < 0) {
                        throw malformed(export, "negative animation notify text length " + characters);
                    }
                    require(in, Math.multiplyExact(characters, 2), "animation notify text");
                    in.take(characters * 2);
                }
            }
            require(in, 4, "animation rate");
            float rate = f32(in);
            skipSequenceLicenseeFields(pkg, in);
            if (startFrame < 0 || sequenceFrames < 0 || startFrame > totalFrames || !Float.isFinite(rate)) {
                throw malformed(export, "invalid animation sequence " + name + " [" + startFrame
                        + ", " + sequenceFrames + ", " + rate + "] for " + totalFrames + " frames");
            }
            result.add(new Sequence(name, startFrame,
                    Math.min(sequenceFrames, totalFrames - startFrame), rate));
        }
        return result;
    }

    private static void skipSequenceLicenseeFields(MapPackage pkg, UnrNative.Cursor in) {
        int licensee = pkg.header.licensee;
        if (licensee <= 0) {
            return;
        }
        if (licensee == 1) {
            require(in, 8, "animation sequence fields");
            in.take(8);
            in.compact();
            return;
        }
        require(in, 12, "animation sequence fields");
        in.take(12);
        in.compact();
        if (licensee >= 20) {
            require(in, 4, "animation sequence field 20");
            in.i32();
        }
        if (licensee >= 25) {
            require(in, 4, "animation sequence field 25");
            in.i32();
        }
        if (licensee == 26) {
            skipArray(in, "animation sequence pairs", 8);
        } else if (licensee > 26) {
            require(in, 1, "animation sequence flag");
            in.u8();
            skipArray(in, "animation sequence pairs", 8);
            int groupCount = arrayCount(in, "animation sequence pair groups", 0);
            for (int group = 0; group < groupCount; group++) {
                require(in, 4, "animation sequence pair group");
                in.i32();
                skipArray(in, "animation sequence pair group pairs", 8);
            }
            require(in, 8, "animation sequence trailing fields");
            in.take(8);
            skipArray(in, "animation sequence trailing pairs", 8);
        }
    }

    private static void validateTopology(MapExport export, MeshData mesh) {
        for (Wedge wedge : mesh.wedges) {
            if (wedge.vertexIndex >= mesh.vertexCount) {
                throw malformed(export, "wedge vertex " + wedge.vertexIndex
                        + " outside 0.." + (mesh.vertexCount - 1));
            }
        }
        for (Face face : mesh.faces) {
            if (face.w0 >= mesh.wedges.length || face.w1 >= mesh.wedges.length || face.w2 >= mesh.wedges.length) {
                throw malformed(export, "face references a wedge outside 0.." + (mesh.wedges.length - 1));
            }
            if (face.materialIndex >= mesh.materials.length) {
                throw malformed(export, "face material " + face.materialIndex
                        + " outside 0.." + (mesh.materials.length - 1));
            }
        }
    }

    private static void writePsk(Path path, MeshData mesh, Sequence sequence) throws Exception {
        if (mesh.wedges.length > 65535) {
            throw new IllegalArgumentException("16-bit PSK cannot hold " + mesh.wedges.length + " wedges");
        }
        LittleEndian out = new LittleEndian();
        out.chunkHeader("ACTRHEAD", 0, 0);
        out.chunkHeader("PNTS0000", 12, mesh.wedges.length);
        for (Wedge wedge : mesh.wedges) {
            float[] p = mesh.position(sequence.startFrame, wedge.vertexIndex);
            out.vector(p);
        }
        out.chunkHeader("VTXW0000", 16, mesh.wedges.length);
        for (int i = 0; i < mesh.wedges.length; i++) {
            Wedge wedge = mesh.wedges[i];
            out.u16(i); // Point index equals wedge index: SV_VertexID addresses the VAT directly.
            out.u16(0);
            out.f32(wedge.u);
            out.f32(wedge.v);
            out.u8(0);
            out.u8(0);
            out.u16(0);
        }
        out.chunkHeader("FACE0000", 12, mesh.faces.length);
        for (Face face : mesh.faces) {
            out.u16(face.w0);
            out.u16(face.w1);
            out.u16(face.w2);
            out.u8(face.materialIndex);
            out.u8(0);
            out.i32(0);
        }
        out.chunkHeader("MATT0000", 88, mesh.materials.length);
        for (int i = 0; i < mesh.materials.length; i++) {
            String texture = mesh.textureName(i);
            out.fixedAscii(texture == null || texture.isEmpty() ? "Material_" + i : texture, 64);
            out.i32(i);
            out.i32(0);
            out.i32(0);
            out.i32(0);
            out.i32(0);
            out.i32(0);
        }
        Files.write(path, out.bytes());
    }

    private static void writeVat(Path path, MeshData mesh, Sequence sequence) throws Exception {
        LittleEndian out = new LittleEndian();
        out.raw(VAT_MAGIC);
        out.i32(mesh.wedges.length);
        out.i32(sequence.frameCount);
        out.f32(sequence.rate);
        for (int frame = 0; frame < sequence.frameCount; frame++) {
            for (Wedge wedge : mesh.wedges) {
                out.vector(mesh.position(sequence.startFrame + frame, wedge.vertexIndex));
            }
        }
        Files.write(path, out.bytes());
    }

    private static String propsText(MeshData mesh) {
        StringBuilder text = new StringBuilder();
        text.append("Class = VertMesh\n");
        text.append("Version = ").append(mesh.version).append('\n');
        text.append("VertexCount = ").append(mesh.vertexCount).append('\n');
        text.append("FrameCount = ").append(mesh.frameCount).append('\n');
        boolean twoSided = false;
        for (Material material : mesh.materials) {
            twoSided |= (material.polygonFlags & PF_TWO_SIDED) != 0;
        }
        text.append("TwoSided = ").append(twoSided ? "true" : "false").append('\n');
        for (int i = 0; i < mesh.materials.length; i++) {
            String reference = mesh.textureReference(i);
            if (reference != null && !reference.isEmpty() && !"null".equals(reference)) {
                text.append("Materials[").append(i).append("] = { Material=Texture'")
                        .append(reference).append("' }\n");
            }
        }
        return text.toString();
    }

    private static Map<String, Object> metadata(MapPackage pkg, MapExport export, MeshData mesh,
            Sequence sequence, String objectName, Path vat) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", 1);
        root.put("object", objectName);
        root.put("exportRef", export.index + 1);
        root.put("packageVersion", pkg.header.version);
        root.put("licenseeVersion", pkg.header.licensee);
        root.put("vertMeshVersion", mesh.version);
        root.put("vertexCount", mesh.vertexCount);
        root.put("wedgeCount", mesh.wedges.length);
        root.put("faceCount", mesh.faces.length);
        root.put("storedFrameCount", mesh.frameCount);
        root.put("sequenceName", sequence.name);
        root.put("sourceStartFrame", sequence.startFrame);
        root.put("frameCount", sequence.frameCount);
        root.put("sequenceRate", sequence.rate);
        root.put("vatVertexCount", mesh.wedges.length);
        root.put("meshScale", mesh.scale);
        root.put("meshOrigin", mesh.origin);
        root.put("rotationOriginPitchYawRoll", mesh.rotation);
        root.put("vatFile", vat.getFileName().toString());
        root.put("vatLayout", "L2VMFRM1; int32 wedgeCount; int32 frameCount; float rate; frame-major float XYZ in UU");
        List<String> textures = new ArrayList<>();
        for (int ref : mesh.textures) {
            textures.add(mesh.referenceText(ref));
        }
        root.put("textures", textures);
        List<Map<String, Object>> materials = new ArrayList<>();
        for (int i = 0; i < mesh.materials.length; i++) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("index", i);
            row.put("polygonFlags", mesh.materials[i].polygonFlags);
            row.put("textureIndex", mesh.materials[i].textureIndex);
            row.put("texture", mesh.textureReference(i));
            materials.add(row);
        }
        root.put("materials", materials);
        return root;
    }

    private static int arrayCount(UnrNative.Cursor in, String label, int elementBytes) {
        int count = in.compact();
        if (count < 0 || count > 10_000_000) {
            throw new IllegalArgumentException("invalid " + label + " count " + count + " at " + in.pos);
        }
        if (elementBytes > 0) {
            in.requireCount(count, elementBytes, 0, label);
        }
        return count;
    }

    private static void skipArray(UnrNative.Cursor in, String label, int elementBytes) {
        int count = arrayCount(in, label, elementBytes);
        in.take(Math.multiplyExact(count, elementBytes));
    }

    private static void skipUInt16Array(UnrNative.Cursor in, String label) {
        skipArray(in, label, 2);
    }

    private static void require(UnrNative.Cursor in, int bytes, String label) {
        if (bytes < 0 || in.remaining() < bytes) {
            throw new IllegalArgumentException("truncated " + label + ": need " + bytes
                    + ", have " + in.remaining() + " at " + in.pos);
        }
    }

    private static int u16(UnrNative.Cursor in) {
        return in.u8() | in.u8() << 8;
    }

    private static float f32(UnrNative.Cursor in) {
        return Float.intBitsToFloat(in.i32());
    }

    private static float[] vector(UnrNative.Cursor in) {
        return new float[]{f32(in), f32(in), f32(in)};
    }

    private static String shortClass(MapExport export) {
        String name = export.classFullName == null ? "" : export.classFullName;
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    private static IllegalArgumentException malformed(MapExport export, String detail) {
        return new IllegalArgumentException("Malformed VertMesh '" + export.objectText + "': " + detail);
    }

    private static String vectorText(float[] v) {
        return String.format(Locale.US, "(%s,%s,%s)", v[0], v[1], v[2]);
    }

    private static String rotatorText(int[] r) {
        return "(" + r[0] + "," + r[1] + "," + r[2] + ")";
    }

    private record Face(int w0, int w1, int w2, int materialIndex) {
    }

    private record Wedge(int vertexIndex, float u, float v) {
    }

    private record Material(int polygonFlags, int textureIndex) {
    }

    private record Sequence(String name, int startFrame, int frameCount, float rate) {
    }

    private static final class MeshData {
        int version;
        int vertexCount;
        int frameCount;
        float[] positions;
        int[] textures;
        float[] scale;
        float[] origin;
        int[] rotation;
        Face[] faces;
        Wedge[] wedges;
        Material[] materials;
        List<Sequence> sequences;
        MapPackage pkg;

        Sequence findSequence(String name) {
            for (Sequence sequence : sequences) {
                if (sequence.name.equalsIgnoreCase(name)) {
                    return sequence;
                }
            }
            return null;
        }

        float[] position(int frame, int vertex) {
            int at = (frame * vertexCount + vertex) * 3;
            float x = (positions[at] - origin[0]) * scale[0];
            float y = (positions[at + 1] - origin[1]) * scale[1];
            float z = (positions[at + 2] - origin[2]) * scale[2];
            // CrumaTor: Quat(URotator.vector()) * centeredAndScaled.
            float ex = -radians(rotation[2]);
            float ey = -radians(rotation[0]);
            float ez = radians(rotation[1]);
            double cx = Math.cos(ex * 0.5), sx = Math.sin(ex * 0.5);
            double cy = Math.cos(ey * 0.5), sy = Math.sin(ey * 0.5);
            double cz = Math.cos(ez * 0.5), sz = Math.sin(ez * 0.5);
            double qw = cx * cy * cz + sx * sy * sz;
            double qx = sx * cy * cz - cx * sy * sz;
            double qy = cx * sy * cz + sx * cy * sz;
            double qz = cx * cy * sz - sx * sy * cz;
            double tx = 2 * (qy * z - qz * y);
            double ty = 2 * (qz * x - qx * z);
            double tz = 2 * (qx * y - qy * x);
            return new float[]{
                    (float) (x + qw * tx + qy * tz - qz * ty),
                    (float) (y + qw * ty + qz * tx - qx * tz),
                    (float) (z + qw * tz + qx * ty - qy * tx)};
        }

        String referenceText(int ref) {
            return UnrPropertyReader.referenceText(pkg, ref);
        }

        String textureReference(int materialIndex) {
            if (materialIndex < 0 || materialIndex >= materials.length) {
                return null;
            }
            int textureIndex = materials[materialIndex].textureIndex;
            return textureIndex >= 0 && textureIndex < textures.length ? referenceText(textures[textureIndex]) : null;
        }

        String textureName(int materialIndex) {
            String reference = textureReference(materialIndex);
            if (reference == null) {
                return null;
            }
            int dot = reference.lastIndexOf('.');
            return dot >= 0 ? reference.substring(dot + 1) : reference;
        }
    }

    private static float radians(int units) {
        return (float) ((short) units * (Math.PI / 32768.0));
    }

    private static final class LittleEndian {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        byte[] bytes() {
            return out.toByteArray();
        }

        void raw(byte[] bytes) {
            out.write(bytes, 0, bytes.length);
        }

        void u8(int value) {
            out.write(value & 0xFF);
        }

        void u16(int value) {
            u8(value);
            u8(value >>> 8);
        }

        void i32(int value) {
            u8(value);
            u8(value >>> 8);
            u8(value >>> 16);
            u8(value >>> 24);
        }

        void f32(float value) {
            i32(Float.floatToIntBits(value));
        }

        void vector(float[] value) {
            f32(value[0]);
            f32(value[1]);
            f32(value[2]);
        }

        void chunkHeader(String id, int dataSize, int dataCount) {
            fixedAscii(id, 20);
            i32(0);
            i32(dataSize);
            i32(dataCount);
        }

        void fixedAscii(String text, int bytes) {
            byte[] encoded = text.getBytes(StandardCharsets.US_ASCII);
            if (encoded.length >= bytes) {
                throw new IllegalArgumentException("ASCII field '" + text + "' exceeds " + (bytes - 1) + " bytes");
            }
            raw(encoded);
            for (int i = encoded.length; i < bytes; i++) {
                u8(0);
            }
        }
    }
}
