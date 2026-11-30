import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Starts Root Files from this computer (build/libs/RootFiles.jar) by running main.py, which knows
 * how to find a phone. Takes the same options as main.py.
 */
public final class Launch {
    public static void main(String[] args) throws Exception {
        File jar = new File(Launch.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        File app = jar.getParentFile().getParentFile().getParentFile();
        String python = System.getProperty("os.name").startsWith("Windows") ? "python" : "python3";

        List<String> command = new ArrayList<>(List.of(python, new File(app, "main.py").getPath()));
        command.addAll(List.of(args));
        // the app was built together with this jar
        command.add("--no-build");

        Process running = new ProcessBuilder(command).inheritIO().start();
        // if this program is stopped, let main.py switch off what it started
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            running.destroy();
            try {
                running.waitFor(60, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }));
        System.exit(running.waitFor());
    }
}
