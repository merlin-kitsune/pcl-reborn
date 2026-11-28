package pcl.freetype;

import java.io.File;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Java agent entry point.
 *
 * <p>The ASM-based implementation is kept in an embedded jar and loaded by a
 * child-first URLClassLoader. This keeps org.objectweb.asm off the application
 * class path, so Fabric's duplicate-ASM check (LoaderUtil.verifyClasspath) does
 * not reject the game when the agent is attached.</p>
 */
public final class FreetypeHintAgent {

    private static final String NESTED_JAR = "META-INF/freetype-asm.jar";
    private static final String IMPL_CLASS = "pcl.freetype.AgentImpl";

    private FreetypeHintAgent() {
    }

    public static void premain(String agentArgs, Instrumentation instrumentation) {
        try {
            File nested = extractNestedJar();
            URLClassLoader loader = new URLClassLoader(new URL[] { nested.toURI().toURL() }, null);
            Class<?> impl = Class.forName(IMPL_CLASS, true, loader);
            impl.getMethod("install", Instrumentation.class).invoke(null, instrumentation);
        } catch (Throwable t) {
            Throwable cause = t;
            if (t instanceof InvocationTargetException && t.getCause() != null) cause = t.getCause();
            System.err.println("[PCL] FreeType hinting patch failed: " + cause);
            cause.printStackTrace();
            // 补丁失败时必须中止，不能静默放行未受保护的 FreeType
            Runtime.getRuntime().halt(1);
        }
    }

    private static File extractNestedJar() throws Exception {
        CodeSource codeSource = FreetypeHintAgent.class.getProtectionDomain().getCodeSource();
        if (codeSource != null && codeSource.getLocation() != null) {
            File self = new File(codeSource.getLocation().toURI());
            if (self.isFile()) {
                try (JarFile jar = new JarFile(self)) {
                    JarEntry entry = jar.getJarEntry(NESTED_JAR);
                    if (entry == null) throw new IllegalStateException("embedded " + NESTED_JAR + " not found");
                    try (InputStream in = jar.getInputStream(entry)) {
                        return copyToTemp(in);
                    }
                }
            }
        }
        try (InputStream in = FreetypeHintAgent.class.getResourceAsStream("/" + NESTED_JAR)) {
            if (in == null) throw new IllegalStateException("embedded " + NESTED_JAR + " not found");
            return copyToTemp(in);
        }
    }

    private static File copyToTemp(InputStream in) throws Exception {
        File temp = File.createTempFile("pcl-freetype-asm-", ".jar");
        temp.deleteOnExit();
        Files.copy(in, temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return temp;
    }
}
