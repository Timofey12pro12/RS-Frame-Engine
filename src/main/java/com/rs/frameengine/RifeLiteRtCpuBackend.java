package com.rs.frameengine;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Reflection-only standalone LiteRT CPU adapter.
 *
 * It adds no Android/LiteRT compile-time dependency to the Fabric mod. The
 * launcher must still provide a compatible LiteRT Java API and native runtime
 * in the game process. This adapter deliberately requests CPU only: it does
 * not infer GPU/NPU selection from renderer names or classpath symbols.
 *
 * All runtime objects are created, used, and closed on the same worker thread.
 */
public final class RifeLiteRtCpuBackend implements RifeInferenceBackend {
    private static final String PREFIX = "com.google.ai.edge.litert.";
    private final Path modelPath;
    private final String expectedSha256;

    private Thread ownerThread;
    private Object environment;
    private Object model;
    private Map<String, Object> inputBuffers = new LinkedHashMap<>();
    private Map<String, Object> outputBuffers = new LinkedHashMap<>();
    private Method writeFloat;
    private Method readFloat;
    private Method run;
    private Method closeBuffer;
    private Method closeModel;
    private Method closeEnvironment;
    private boolean loaded;
    private final float[] timestepTensor = new float[1];

    public RifeLiteRtCpuBackend(Path modelPath, String expectedSha256) {
        this.modelPath = Objects.requireNonNull(modelPath, "modelPath");
        this.expectedSha256 = Objects.requireNonNull(expectedSha256, "expectedSha256");
    }

    @Override
    public void load() throws Exception {
        if (loaded) throw new IllegalStateException("RIFE backend is already loaded");
        ownerThread = Thread.currentThread();
        try {
            if (!RifeModelStore.isVerified(modelPath, expectedSha256)) {
                throw new IllegalStateException(
                        "RIFE model file is missing or has not passed SHA-256 verification");
            }

            ClassLoader loader = effectiveLoader();
            Class<?> acceleratorClass = Class.forName(PREFIX + "Accelerator", true, loader);
            Class<?> optionsClass = Class.forName(
                    PREFIX + "CompiledModel$Options", true, loader);
            Class<?> environmentClass = Class.forName(PREFIX + "Environment", true, loader);
            Class<?> modelClass = Class.forName(PREFIX + "CompiledModel", true, loader);
            Class<?> tensorBufferClass = Class.forName(PREFIX + "TensorBuffer", true, loader);

            // Resolve teardown methods before allocating native runtime objects,
            // so partial initialization can still release everything it created.
            closeModel = modelClass.getMethod("close");
            closeEnvironment = environmentClass.getMethod("close");
            closeBuffer = tensorBufferClass.getMethod("close");

            Object cpu = readStaticField(acceleratorClass, "CPU");
            Object options = createCpuOptions(optionsClass, acceleratorClass, cpu);

            Method environmentFactory = environmentClass.getMethod("create");
            requireStatic(environmentFactory, "Environment.create");
            environment = invoke(environmentFactory, null);

            Method modelFactory = modelClass.getMethod(
                    "create", String.class, optionsClass, environmentClass);
            requireStatic(modelFactory, "CompiledModel.create(filePath, options, environment)");
            model = invoke(modelFactory, null, modelPath.toAbsolutePath().toString(),
                    options, environment);

            validateTensor(modelClass, "getInputTensorType", "frame0", true);
            validateTensor(modelClass, "getInputTensorType", "frame1", true);
            validateTensor(modelClass, "getInputTensorType", "timestep", false);
            validateTensor(modelClass, "getOutputTensorType",
                    "interpolated_frame", true);

            Method createInput = modelClass.getMethod(
                    "createInputBuffer", String.class, String.class);
            Method createOutput = modelClass.getMethod(
                    "createOutputBuffer", String.class, String.class);
            inputBuffers.put("frame0", invoke(createInput, model,
                    "frame0", RifeModelContract.SIGNATURE));
            inputBuffers.put("frame1", invoke(createInput, model,
                    "frame1", RifeModelContract.SIGNATURE));
            inputBuffers.put("timestep", invoke(createInput, model,
                    "timestep", RifeModelContract.SIGNATURE));
            outputBuffers.put("interpolated_frame", invoke(createOutput, model,
                    "interpolated_frame", RifeModelContract.SIGNATURE));

            writeFloat = tensorBufferClass.getMethod("writeFloat", float[].class);
            readFloat = tensorBufferClass.getMethod("readFloat");
            run = modelClass.getMethod("run", Map.class, Map.class, String.class);
            loaded = true;
        } catch (Throwable failure) {
            releaseResources();
            throw asException("Unable to initialize standalone LiteRT CPU backend", failure);
        }
    }

    @Override
    public void infer(float[] frame0Nchw, float[] frame1Nchw,
                      float timestep, float[] outputNchw) throws Exception {
        checkOwner();
        if (!loaded) throw new IllegalStateException("RIFE backend is not loaded");
        requireTensor(frame0Nchw, "frame0");
        requireTensor(frame1Nchw, "frame1");
        requireTensor(outputNchw, "output");
        RifeModelContract.validateTimestep(timestep);

        invoke(writeFloat, inputBuffers.get("frame0"), (Object) frame0Nchw);
        invoke(writeFloat, inputBuffers.get("frame1"), (Object) frame1Nchw);
        timestepTensor[0] = timestep;
        invoke(writeFloat, inputBuffers.get("timestep"), (Object) timestepTensor);
        invoke(run, model, inputBuffers, outputBuffers, RifeModelContract.SIGNATURE);

        float[] result = (float[]) invoke(readFloat, outputBuffers.get("interpolated_frame"));
        if (result == null || result.length != RifeFrameCodec.FLOATS_PER_FRAME) {
            throw new IllegalStateException("LiteRT returned an invalid RIFE output tensor");
        }
        System.arraycopy(result, 0, outputNchw, 0, result.length);
    }

    @Override
    public Accelerator getSelectedAccelerator() {
        return loaded ? Accelerator.CPU : Accelerator.UNKNOWN;
    }

    @Override
    public String getRuntimeName() {
        return "LiteRT standalone CPU";
    }

    @Override
    public void close() {
        if (ownerThread != null && Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("LiteRT resources must be closed on their owner thread");
        }
        releaseResources();
        loaded = false;
    }

    private void validateTensor(Class<?> modelClass, String methodName, String tensorName,
                                boolean frame) throws Exception {
        Method metadataMethod = modelClass.getMethod(
                methodName, String.class, String.class);
        Object metadata = invoke(metadataMethod, model, tensorName, RifeModelContract.SIGNATURE);
        if (metadata == null) throw new IllegalStateException("Missing tensor metadata: " + tensorName);

        Object elementType = invoke(metadata.getClass().getMethod("getElementType"), metadata);
        String typeName = String.valueOf(elementType).toUpperCase(java.util.Locale.ROOT);
        String dataType = typeName.contains("FLOAT") || typeName.contains("FP32")
                ? RifeModelContract.FLOAT32 : typeName;

        Object layout = invoke(metadata.getClass().getMethod("getLayout"), metadata);
        if (layout == null) throw new IllegalStateException("Missing tensor layout: " + tensorName);
        Object dimensions = invoke(layout.getClass().getMethod("getDimensions"), layout);
        int[] shape = dimensionsToInts(dimensions);

        int[] expected = frame ? RifeModelContract.frameShape()
                : RifeModelContract.timestepShape();
        RifeModelContract.TensorSpec spec =
                new RifeModelContract.TensorSpec(tensorName, dataType, shape);
        // Validate each tensor against the public contract without trusting
        // buffer order or a renderer-specific assumption.
        if (!tensorName.equals(spec.getName())
                || !RifeModelContract.FLOAT32.equalsIgnoreCase(spec.getDataType())
                || !java.util.Arrays.equals(expected, spec.getShape())) {
            throw new IllegalStateException("LiteRT tensor metadata mismatch for " + tensorName
                    + ": type=" + dataType + ", shape="
                    + java.util.Arrays.toString(shape));
        }
    }

    private static int[] dimensionsToInts(Object dimensions) {
        if (dimensions instanceof int[] values) return values.clone();
        if (dimensions instanceof long[] values) {
            int[] result = new int[values.length];
            for (int i = 0; i < values.length; i++) {
                if (values[i] < Integer.MIN_VALUE || values[i] > Integer.MAX_VALUE) {
                    throw new IllegalStateException("Tensor dimension is out of range");
                }
                result[i] = (int) values[i];
            }
            return result;
        }
        throw new IllegalStateException("Unsupported LiteRT tensor dimensions type: "
                + (dimensions == null ? "null" : dimensions.getClass().getName()));
    }

    private static void requireTensor(float[] value, String name) {
        if (value == null || value.length != RifeFrameCodec.FLOATS_PER_FRAME) {
            throw new IllegalArgumentException(name + " must contain exactly "
                    + RifeFrameCodec.FLOATS_PER_FRAME + " float values");
        }
    }

    private void checkOwner() {
        if (ownerThread == null || Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("LiteRT calls must stay on the initialization thread");
        }
    }

    private void releaseResources() {
        closeBuffers(outputBuffers);
        closeBuffers(inputBuffers);
        outputBuffers.clear();
        inputBuffers.clear();
        closeQuietly(model, closeModel);
        closeQuietly(environment, closeEnvironment);
        model = null;
        environment = null;
    }

    private void closeBuffers(Map<String, Object> buffers) {
        if (closeBuffer == null || buffers == null) return;
        for (Object buffer : buffers.values()) closeQuietly(buffer, closeBuffer);
    }

    private static void closeQuietly(Object target, Method close) {
        if (target == null || close == null) return;
        try {
            invoke(close, target);
        } catch (Exception ignored) {
            // Continue releasing the remaining native resources.
        }
    }

    private static Object createCpuOptions(Class<?> optionsClass, Class<?> acceleratorClass,
                                            Object cpu) throws Exception {
        try {
            Constructor<?> single = optionsClass.getConstructor(acceleratorClass);
            return single.newInstance(cpu);
        } catch (NoSuchMethodException noSingleAcceleratorConstructor) {
            Class<?> acceleratorArray = Array.newInstance(acceleratorClass, 0).getClass();
            Constructor<?> varargs = optionsClass.getConstructor(acceleratorArray);
            Object values = Array.newInstance(acceleratorClass, 1);
            Array.set(values, 0, cpu);
            return varargs.newInstance(values);
        }
    }

    private static Object readStaticField(Class<?> type, String name) throws Exception {
        Field field = type.getField(name);
        if (!Modifier.isStatic(field.getModifiers())) {
            throw new IllegalStateException(type.getName() + "." + name + " is not static");
        }
        return field.get(null);
    }

    private static void requireStatic(Method method, String label) {
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new IllegalStateException(label + " is not static");
        }
    }

    private static Object invoke(Method method, Object target, Object... args) throws Exception {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException wrapped) {
            Throwable cause = wrapped.getCause() == null ? wrapped : wrapped.getCause();
            throw asException("LiteRT call failed: " + method.getName(), cause);
        }
    }

    private static Exception asException(String message, Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof InvocationTargetException wrapped
                && wrapped.getCause() != null) {
            cause = wrapped.getCause();
        }
        if (cause instanceof Exception exception) {
            return new Exception(message + ": " + exception.getMessage(), exception);
        }
        if (cause instanceof LinkageError linkage) {
            return new Exception(message + ": " + linkage.getMessage(), linkage);
        }
        return new Exception(message, cause);
    }

    private static ClassLoader effectiveLoader() {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        return loader != null ? loader : RifeLiteRtCpuBackend.class.getClassLoader();
    }
}
