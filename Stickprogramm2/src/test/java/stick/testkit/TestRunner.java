package stick.testkit;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Führt alle Tests aus, ohne JUnit.
 *
 * <p>Ein Test ist jede Klasse namens {@code *Test} mit öffentlichem
 * Standardkonstruktor; jede öffentliche Methode {@code test*()} ohne Parameter wird
 * mit einer frischen Instanz ausgeführt.</p>
 *
 * <pre>java -cp classes stick.testkit.TestRunner classes [paket.präfix ...]</pre>
 *
 * <p>Ohne Präfix laufen alle Tests unter {@code classes}. Rückgabecode 1, wenn
 * einer fehlschlägt.</p>
 */
public final class TestRunner {

    private TestRunner() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("Aufruf: TestRunner <klassenordner> [paket.präfix ...]");
            System.exit(2);
        }
        Path root = Paths.get(args[0]);
        List<String> prefixes = Arrays.asList(args).subList(1, args.length);
        List<String> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            files.filter(p -> p.getFileName().toString().endsWith("Test.class"))
                    .sorted(Comparator.naturalOrder())
                    .forEach(p -> {
                        String rel = root.relativize(p).toString();
                        String name = rel.substring(0, rel.length() - ".class".length())
                                .replace('/', '.').replace('\\', '.');
                        if (!name.contains("$") && (prefixes.isEmpty()
                                || prefixes.stream().anyMatch(name::startsWith))) {
                            classes.add(name);
                        }
                    });
        }

        int passed = 0;
        int failed = 0;
        long t0 = System.nanoTime();
        for (String name : classes) {
            Class<?> type;
            try {
                type = Class.forName(name);
            } catch (ClassNotFoundException e) {
                System.out.println("FEHLT  " + name);
                failed++;
                continue;
            }
            if (Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            Method[] methods = type.getMethods();
            Arrays.sort(methods, Comparator.comparing(Method::getName));
            for (Method m : methods) {
                if (!m.getName().startsWith("test") || m.getParameterCount() != 0
                        || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                long s = System.nanoTime();
                try {
                    Object instance = type.getDeclaredConstructor().newInstance();
                    m.invoke(instance);
                    passed++;
                    System.out.printf("ok     %s.%s (%d ms)%n", type.getSimpleName(), m.getName(),
                            (System.nanoTime() - s) / 1_000_000);
                } catch (InvocationTargetException e) {
                    failed++;
                    Throwable cause = e.getCause();
                    System.out.printf("FEHLER %s.%s: %s%n", type.getSimpleName(), m.getName(), cause);
                    StackTraceElement[] trace = cause.getStackTrace();
                    for (int i = 0; i < Math.min(6, trace.length); i++) {
                        System.out.println("         bei " + trace[i]);
                    }
                } catch (ReflectiveOperationException e) {
                    failed++;
                    System.out.printf("FEHLER %s.%s: %s%n", type.getSimpleName(), m.getName(), e);
                }
            }
        }
        System.out.printf("%n%d bestanden, %d fehlgeschlagen (%d ms)%n", passed, failed,
                (System.nanoTime() - t0) / 1_000_000);
        System.exit(failed == 0 ? 0 : 1);
    }
}
