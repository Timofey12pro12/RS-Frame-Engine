package com.rs.frameengine;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Non-invasive classpath probe for LiteRT integration inside a Fabric launcher.
 *
 * This does not initialize LiteRT, load a model, request an accelerator, or
 * claim that a device can execute RIFE. It only reports API symbols visible to
 * the supplied class loader. Actual availability must be confirmed by creating
 * a model and successfully running a validated inference.
 */
public final class RifeRuntimeProbe {
    private static final String COMPILED_MODEL =
            "com.google.ai.edge.litert.CompiledModel";
    private static final String ACCELERATOR =
            "com.google.ai.edge.litert.Accelerator";
    private static final String PLAY_SERVICES_ENTRY =
            "com.google.android.gms.litert.LiteRt";

    public enum Distribution {
        UNAVAILABLE,
        STANDALONE_CANDIDATE,
        PLAY_SERVICES_CANDIDATE,
        AMBIGUOUS
    }

    public static final class Result {
        private final Distribution distribution;
        private final boolean compiledModelApi;
        private final boolean acceleratorApi;
        private final boolean playServicesEntryPoint;
        private final boolean compiledModelMethods;
        private final boolean tensorBufferMethods;
        private final List<String> acceleratorSymbols;

        private Result(Distribution distribution, boolean compiledModelApi,
                       boolean acceleratorApi, boolean playServicesEntryPoint,
                       boolean compiledModelMethods, boolean tensorBufferMethods,
                       List<String> acceleratorSymbols) {
            this.distribution = distribution;
            this.compiledModelApi = compiledModelApi;
            this.acceleratorApi = acceleratorApi;
            this.playServicesEntryPoint = playServicesEntryPoint;
            this.compiledModelMethods = compiledModelMethods;
            this.tensorBufferMethods = tensorBufferMethods;
            this.acceleratorSymbols = Collections.unmodifiableList(
                    new ArrayList<>(acceleratorSymbols));
        }

        public Distribution getDistribution() { return distribution; }
        public boolean hasCompiledModelApi() { return compiledModelApi; }
        public boolean hasAcceleratorApi() { return acceleratorApi; }
        public boolean hasPlayServicesEntryPoint() { return playServicesEntryPoint; }
        public boolean hasCompiledModelMethods() { return compiledModelMethods; }
        public boolean hasTensorBufferMethods() { return tensorBufferMethods; }
        public List<String> getAcceleratorSymbols() { return acceleratorSymbols; }

        public boolean isNpuSymbolPresent() {
            return acceleratorSymbols.contains("NPU");
        }

        public String describe() {
            if (distribution == Distribution.UNAVAILABLE) {
                return "LiteRT API classes are not visible to the game class loader";
            }
            return "LiteRT classpath candidate: " + distribution
                    + "; CompiledModel methods=" + compiledModelMethods
                    + "; TensorBuffer methods=" + tensorBufferMethods
                    + "; accelerator symbols=" + acceleratorSymbols
                    + "; runtime/device/model execution is not yet verified";
        }
    }

    private RifeRuntimeProbe() {}

    public static Result inspect(ClassLoader loader) {
        ClassLoader effectiveLoader = loader != null
                ? loader : RifeRuntimeProbe.class.getClassLoader();

        boolean compiled = hasClass(COMPILED_MODEL, effectiveLoader);
        boolean accelerator = hasClass(ACCELERATOR, effectiveLoader);
        boolean playServices = hasClass(PLAY_SERVICES_ENTRY, effectiveLoader);
        List<String> symbols = accelerator
                ? readPublicStaticSymbols(ACCELERATOR, effectiveLoader)
                : List.of();
        boolean modelMethods = compiled && hasMethods(COMPILED_MODEL, effectiveLoader,
                "createInputBuffers", "createOutputBuffers", "run", "close");
        boolean tensorMethods = hasClass("com.google.ai.edge.litert.TensorBuffer", effectiveLoader)
                && hasMethods("com.google.ai.edge.litert.TensorBuffer", effectiveLoader,
                "writeFloat", "readFloat", "close");

        Distribution distribution;
        if (!compiled || !accelerator) {
            distribution = Distribution.UNAVAILABLE;
        } else if (playServices) {
            distribution = Distribution.PLAY_SERVICES_CANDIDATE;
        } else {
            distribution = Distribution.STANDALONE_CANDIDATE;
        }

        return new Result(distribution, compiled, accelerator, playServices,
                modelMethods, tensorMethods, symbols);
    }

    private static boolean hasClass(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasMethods(String className, ClassLoader loader, String... names) {
        try {
            Class<?> type = Class.forName(className, false, loader);
            Method[] methods = type.getMethods();
            for (String name : names) {
                boolean found = false;
                for (Method method : methods) {
                    if (method.getName().equals(name)) {
                        found = true;
                        break;
                    }
                }
                if (!found) return false;
            }
            return true;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static List<String> readPublicStaticSymbols(String className, ClassLoader loader) {
        try {
            Class<?> type = Class.forName(className, false, loader);
            Field[] fields = type.getFields();
            List<String> symbols = new ArrayList<>();
            for (Field field : fields) {
                int modifiers = field.getModifiers();
                if (Modifier.isStatic(modifiers) && field.getType() == type) {
                    symbols.add(field.getName());
                }
            }
            Collections.sort(symbols);
            return symbols;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return List.of();
        }
    }
}
