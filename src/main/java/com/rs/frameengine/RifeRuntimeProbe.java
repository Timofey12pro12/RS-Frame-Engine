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
    private static final String TENSOR_TYPE = "com.google.ai.edge.litert.TensorType";
    private static final String TENSOR_LAYOUT = "com.google.ai.edge.litert.TensorType$Layout";
    private static final String MODEL_OPTIONS = "com.google.ai.edge.litert.CompiledModel$Options";
    private static final String ENVIRONMENT = "com.google.ai.edge.litert.Environment";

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
        private final boolean modelFactoryMethod;
        private final boolean tensorMetadataMethods;
        private final boolean standaloneCpuBootstrap;
        private final List<String> acceleratorSymbols;

        private Result(Distribution distribution, boolean compiledModelApi,
                       boolean acceleratorApi, boolean playServicesEntryPoint,
                       boolean compiledModelMethods, boolean tensorBufferMethods,
                       boolean modelFactoryMethod, boolean tensorMetadataMethods,
                       boolean standaloneCpuBootstrap, List<String> acceleratorSymbols) {
            this.distribution = distribution;
            this.compiledModelApi = compiledModelApi;
            this.acceleratorApi = acceleratorApi;
            this.playServicesEntryPoint = playServicesEntryPoint;
            this.compiledModelMethods = compiledModelMethods;
            this.tensorBufferMethods = tensorBufferMethods;
            this.modelFactoryMethod = modelFactoryMethod;
            this.tensorMetadataMethods = tensorMetadataMethods;
            this.standaloneCpuBootstrap = standaloneCpuBootstrap;
            this.acceleratorSymbols = Collections.unmodifiableList(
                    new ArrayList<>(acceleratorSymbols));
        }

        public Distribution getDistribution() { return distribution; }
        public boolean hasCompiledModelApi() { return compiledModelApi; }
        public boolean hasAcceleratorApi() { return acceleratorApi; }
        public boolean hasPlayServicesEntryPoint() { return playServicesEntryPoint; }
        public boolean hasCompiledModelMethods() { return compiledModelMethods; }
        public boolean hasTensorBufferMethods() { return tensorBufferMethods; }
        public boolean hasModelFactoryMethod() { return modelFactoryMethod; }
        public boolean hasTensorMetadataMethods() { return tensorMetadataMethods; }
        public boolean hasStandaloneCpuBootstrap() { return standaloneCpuBootstrap; }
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
                    + "; model factory=" + modelFactoryMethod
                    + "; tensor metadata=" + tensorMetadataMethods
                    + "; standalone CPU bootstrap=" + standaloneCpuBootstrap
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
        boolean modelMethods = compiled && hasCompiledModelExecutionMethods(effectiveLoader);
        boolean tensorMethods = hasTensorBufferExecutionMethods(effectiveLoader);
        boolean modelFactory = compiled && hasModelFactoryMethod(effectiveLoader);
        boolean tensorMetadata = hasTensorMetadataMethods(effectiveLoader);
        boolean cpuBootstrap = hasStandaloneCpuBootstrap(effectiveLoader);

        Distribution distribution;
        if (!compiled || !accelerator) {
            distribution = Distribution.UNAVAILABLE;
        } else if (playServices) {
            distribution = Distribution.PLAY_SERVICES_CANDIDATE;
        } else {
            distribution = Distribution.STANDALONE_CANDIDATE;
        }

        return new Result(distribution, compiled, accelerator, playServices,
                modelMethods, tensorMethods, modelFactory, tensorMetadata, cpuBootstrap, symbols);
    }

    private static boolean hasCompiledModelExecutionMethods(ClassLoader loader) {
        try {
            Class<?> model = Class.forName(COMPILED_MODEL, false, loader);
            boolean inputFactory = hasMethod(model, "createInputBuffers")
                    || hasMethod(model, "createInputBuffers", String.class);
            boolean outputFactory = hasMethod(model, "createOutputBuffers")
                    || hasMethod(model, "createOutputBuffers", String.class);
            boolean listRun = hasMethod(model, "run", List.class, List.class)
                    || hasMethod(model, "run", List.class, List.class, String.class);
            return inputFactory && outputFactory && listRun && hasMethod(model, "close");
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasTensorBufferExecutionMethods(ClassLoader loader) {
        try {
            Class<?> buffer = Class.forName(
                    "com.google.ai.edge.litert.TensorBuffer", false, loader);
            return hasMethod(buffer, "writeFloat", float[].class)
                    && hasMethod(buffer, "readFloat")
                    && hasMethod(buffer, "close");
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasMethod(Class<?> type, String name, Class<?>... parameters) {
        try {
            type.getMethod(name, parameters);
            return true;
        } catch (NoSuchMethodException | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasModelFactoryMethod(ClassLoader loader) {
        try {
            Class<?> model = Class.forName(COMPILED_MODEL, false, loader);
            Class<?> options = Class.forName(MODEL_OPTIONS, false, loader);
            Class<?> environment = null;
            try { environment = Class.forName(ENVIRONMENT, false, loader); }
            catch (ClassNotFoundException optionalEnvironment) { /* standalone two-argument API */ }
            for (Method method : model.getMethods()) {
                Class<?>[] p = method.getParameterTypes();
                boolean pathAndOptions = p.length == 2 && p[0] == String.class
                        && p[1] == options;
                boolean pathOptionsAndEnvironment = environment != null && p.length == 3
                        && p[0] == String.class && p[1] == options && p[2] == environment;
                if (method.getName().equals("create") && Modifier.isStatic(method.getModifiers())
                        && (pathAndOptions || pathOptionsAndEnvironment)
                        && method.getReturnType() == model) return true;
            }
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
        return false;
    }

    private static boolean hasStandaloneCpuBootstrap(ClassLoader loader) {
        try {
            Class<?> accelerator = Class.forName(ACCELERATOR, false, loader);
            Class<?> options = Class.forName(MODEL_OPTIONS, false, loader);
            Class<?> environment = null;
            try { environment = Class.forName(ENVIRONMENT, false, loader); }
            catch (ClassNotFoundException optionalEnvironment) { /* two-argument factory may not need it */ }
            Class<?> model = Class.forName(COMPILED_MODEL, false, loader);
            Field cpu = accelerator.getField("CPU");
            if (!Modifier.isStatic(cpu.getModifiers()) || cpu.getType() != accelerator) {
                return false;
            }
            boolean optionsConstructor = false;
            for (java.lang.reflect.Constructor<?> constructor : options.getConstructors()) {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length == 1
                        && (parameters[0] == accelerator
                        || (parameters[0].isArray()
                        && parameters[0].getComponentType() == accelerator))) {
                    optionsConstructor = true;
                    break;
                }
            }
            boolean twoArgumentFactory = hasMethod(model, "create", String.class, options);
            boolean threeArgumentFactory = environment != null
                    && hasMethod(model, "create", String.class, options, environment)
                    && hasMethod(environment, "create");
            return optionsConstructor && (twoArgumentFactory || threeArgumentFactory);
        } catch (ClassNotFoundException | NoSuchFieldException | NoSuchMethodException
                 | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasTensorMetadataMethods(ClassLoader loader) {
        try {
            Class<?> tensorType = Class.forName(TENSOR_TYPE, false, loader);
            Class<?> layoutType = Class.forName(TENSOR_LAYOUT, false, loader);
            boolean elementType = hasNoArgMethod(tensorType, "getElementType");
            boolean layout = hasNoArgMethod(tensorType, "getLayout");
            Class<?> model = Class.forName(COMPILED_MODEL, false, loader);
            boolean inputMetadata = hasMethod(model, "getInputTensorType", String.class)
                    || hasMethod(model, "getInputTensorType", String.class, String.class);
            boolean outputMetadata = hasMethod(model, "getOutputTensorType", String.class)
                    || hasMethod(model, "getOutputTensorType", String.class, String.class);
            return elementType && layout && hasNoArgMethod(layoutType, "getDimensions")
                    && inputMetadata && outputMetadata;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasNoArgMethod(Class<?> type, String name) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 0) return true;
        }
        return false;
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
