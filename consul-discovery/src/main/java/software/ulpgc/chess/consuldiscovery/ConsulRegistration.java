package software.ulpgc.chess.consuldiscovery;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class ConsulRegistration implements AutoCloseable {
    private static final String SERVICES_PATH = "/v1/agent/service/";
    private static final System.Logger LOGGER = System.getLogger(ConsulRegistration.class.getName());

    private final String instance;
    private final HttpClient client;
    private final HttpRequest findRegistration;
    private final HttpRequest register;
    private final HttpRequest deregister;
    private final ScheduledExecutorService worker;
    private boolean consulUnavailable;

    private ConsulRegistration(URI consul, String service, String instance, int port) {
        this.instance = instance;
        findRegistration = requestTo(consul, instance).GET().build();
        register = requestTo(consul, "register")
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(registrationJson(service, instance, port)))
                .build();
        deregister = requestTo(consul, "deregister/" + instance).PUT(HttpRequest.BodyPublishers.noBody()).build();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform()
                .daemon().name("consul-registration-" + instance).factory());
        worker.scheduleWithFixedDelay(this::ensureRegistration, 0, 3, TimeUnit.SECONDS);
    }

    public static ConsulRegistration startIfConfigured(String service, int port) {
        String consul = System.getenv("REGALIA_CONSUL_URL");
        if (consul == null || consul.isBlank()) return null;
        String instance = System.getenv("REGALIA_CONSUL_INSTANCE");
        if (instance == null || !instance.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"))
            throw new IllegalArgumentException("REGALIA_CONSUL_INSTANCE must be a unique Docker hostname.");
        return new ConsulRegistration(URI.create(consul), service, instance, port);
    }

    private synchronized void ensureRegistration() {
        if (worker.isShutdown()) return;
        try {
            int status = send(findRegistration);
            if (status == 404) requireSuccess(send(register));
            else requireSuccess(status);
            consulUnavailable = false;
        } catch (IOException exception) {
            if (!consulUnavailable)
                LOGGER.log(System.Logger.Level.WARNING, "Consul registration for {0} will be retried. {1}",
                        instance, exception.getMessage());
            consulUnavailable = true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public synchronized void close() {
        if (worker.isShutdown()) return;
        worker.shutdown();
        try {
            int status = send(deregister);
            if (status != 404) requireSuccess(status);
        } catch (IOException exception) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not deregister {0} from Consul. {1}",
                    instance, exception.getMessage());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            client.close();
        }
    }

    private int send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static void requireSuccess(int status) throws IOException {
        if (status != 200) throw new IOException("Consul returned HTTP " + status + ".");
    }

    private static HttpRequest.Builder requestTo(URI consul, String path) {
        return HttpRequest.newBuilder(consul.resolve(SERVICES_PATH + path)).timeout(Duration.ofSeconds(3));
    }

    private static String registrationJson(String service, String instance, int port) {
        var check = new JsonObject();
        check.addProperty("HTTP", "http://" + instance + ":" + port + "/health");
        check.addProperty("Interval", "5s");
        check.addProperty("Timeout", "2s");
        check.addProperty("DeregisterCriticalServiceAfter", "10m");

        var registration = new JsonObject();
        registration.addProperty("ID", instance);
        registration.addProperty("Name", service);
        registration.addProperty("Address", instance);
        registration.addProperty("Port", port);
        registration.add("Check", check);
        return registration.toString();
    }
}
