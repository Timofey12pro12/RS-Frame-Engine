package com.rs.frameengine;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.List;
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
    private List<?> inputBuffers = List.of();
    private List<?> outputBuffers = List.of();
    private Method writeFloat;
    private Method readFloat;
    private Method run;
    private Method createInputs;
    private Method createOutputs;
    private Method inputTensorMetadata;
    private Method outputTensorMetadata;
    private Method tensorElementType;
    private Method tensorLayout;
    private Method layoutDimensions;
    private boolean signatureAwareBuffers;
    private boolean signatureAwareMetadata;
    private boolean signatureAwareRun;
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
            Class<?> environmentClass = loadOptionalClass(PREFIX + "Environment", loader);
            Class<?> modelClass = Class.forName(PREFIX + "CompiledModel", true, loader);
            Class<?> tensorBufferClass = Class.forName(PREFIX + "TensorBuffer", true, loader);
            Class<?> tensorTypeClass = Class.forName(PREFIX + "TensorType", false, loader);
            Class<?> tensorLayoutClass = Class.forName(PREFIX + "TensorType$Layout", false, loader);
            // Resolve methods from the public API classes, not the concrete runtime
            // implementation classes returned by JNI. Kotlin Layout exposes dimensions
            // as List<Integer> in current LiteRT releases.
            tensorElementType = tensorTypeClass.getMethod("getElementType");
            tensorLayout = tensorTypeClass.getMethod("getLayout");
            layoutDimensions = tensorLayoutClass.getMethod("getDimensions");

            // Resolve teardown methods before allocating native runtime objects,
            // so partial initialization can still release everything it created.
            closeModel = modelClass.getMethod("close");
            if (environmentClass != null) closeEnvironment = findMethod(environmentClass, "close");
            closeBuffer = tensorBufferClass.getMethod("close");

            Object cpu = readStaticField(acceleratorClass, "CPU");
            Object options = createCpuOptions(optionsClass, acceleratorClass, cpu);

            Method modelFactory = findMethod(modelClass, "create", String.class, optionsClass);
            if (modelFactory != null) {
                requireStatic(modelFactory, "CompiledModel.create(filePath, options)");
                model = invoke(modelFactory, null, modelPath.toAbsolutePath().toString(), options);
            } else {
                Method environmentFactory = findMethod(environmentClass, "create");
                modelFactory = findMethod(modelClass, "create",
                        String.class, optionsClass, environmentClass);
                if (environmentFactory == null || modelFactory == null
                        || !Modifier.isStatic(environmentFactory.getModifiers())) {
                    throw new NoSuchMethodException(
                            "No supported standalone CompiledModel.create overload");
                }
                environment = invoke(environmentFactory, null);
                requireStatic(modelFactory, "CompiledModel.create(filePath, options, environment)");
                model = invoke(modelFactory, null, modelPath.toAbsolutePath().toString(),
                        options, environment);
            }

            inputTensorMetadata = findMethod(modelClass, "getInputTensorType", String.class, String.class);
            if (inputTensorMetadata == null) inputTensorMetadata = findMethod(modelClass, "getInputTensorType", String.class);
            outputTensorMetadata = findMethod(modelClass, "getOutputTensorType", String.class, String.class);
            if (outputTensorMetadata == null) outputTensorMetadata = findMethod(modelClass, "getOutputTensorType", String.class);
            if (inputTensorMetadata == null || outputTensorMetadata == null) {
                throw new NoSuchMethodException("LiteRT tensor metadata methods are unavailable");
            }
            signatureAwareMetadata = inputTensorMetadata.getParameterCount() == 2;
            validateTensor("frame0", true);
            validateTensor("frame1", true);
            validateTensor("timestep", false);
            validateOutputTensor("interpolated_frame");

            createInputs = findMethod(modelClass, "createInputBuffers", String.class);
            createOutputs = findMethod(modelClass, "createOutputBuffers", String.class);
            signatureAwareBuffers = createInputs != null && createOutputs != null;
            if (!signatureAwareBuffers) {
                createInputs = findMethod(modelClass, "createInputBuffers");
                createOutputs = findMethod(modelClass, "createOutputBuffers");
            }
            if (createInputs == null || createOutputs == null) {
                throw new NoSuchMethodException("LiteRT input/output buffer factory methods are unavailable");
            }
            inputBuffers = (List<?>) (signatureAwareBuffers
                    ? invoke(createInputs, model, RifeModelContract.SIGNATURE)
                    : invoke(createInputs, model));
            outputBuffers = (List<?>) (signatureAwareBuffers
                    ? invoke(createOutputs, model, RifeModelContract.SIGNATURE)
                    : invoke(createOutputs, model));
            if (inputBuffers.size() != 3 || outputBuffers.size() != 1) {
                throw new IllegalStateException("LiteRT returned an unexpected RIFE buffer count");
            }

            writeFloat = tensorBufferClass.getMethod("writeFloat", float[].class);
            readFloat = tensorBufferClass.getMethod("readFloat");
            run = findMethod(modelClass, "run", List.class, List.class, String.class);
            signatureAwareRun = run != null;
            if (run == null) run = findMethod(modelClass, "run", List.class, List.class);
            if (run == null) throw new NoSuchMethodException("LiteRT run(List,List) is unavailable");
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

        invoke(writeFloat, inputBuffers.get(0), (Object) frame0Nchw);
        invoke(writeFloat, inputBuffers.get(1), (Object) frame1Nchw);
        timestepTensor[0] = timestep;
        invoke(writeFloat, inputBuffers.get(2), (Object) timestepTensor);
        if (signatureAwareRun) invoke(run, model, inputBuffers, outputBuffers, RifeModelContract.SIGNATURE);
        else invoke(run, model, inputBuffers, outputBuffers);

        float[] result = (float[]) invoke(readFloat, outputBuffers.get(0));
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

    private void validateTensor(String tensorName, boolean frame) throws Exception {
        Object metadata = signatureAwareMetadata
                ? invoke(inputTensorMetadata, model, tensorName, RifeModelContract.SIGNATURE)
                : invoke(inputTensorMetadata, model, tensorName);
        validateTensorMetadata(metadata, tensorName, frame);
    }

    private void validateOutputTensor(String tensorName) throws Exception {
        Object metadata = signatureAwareMetadata
                ? invoke(outputTensorMetadata, model, tensorName, RifeModelContract.SIGNATURE)
                : invoke(outputTensorMetadata, model, tensorName);
        validateTensorMetadata(metadata, tensorName, true);
    }

    private void validateTensorMetadata(Object metadata, String tensorName,
                                        boolean frame) throws Exception {
        if (metadata == null) throw new IllegalStateException("Missing tensor metadata: " + tensorName);
        Object elementType = invoke(tensorElementType, metadata);
        String typeName = String.valueOf(elementType).toUpperCase(java.util.Locale.ROOT);
        String dataType = typeName.contains("FLOAT") || typeName.contains("FP32")
                ? RifeModelContract.FLOAT32 : typeName;
        Object layout = invoke(tensorLayout, metadata);
        if (layout == null) throw new IllegalStateException("Missing tensor layout: " + tensorName);
        Object dimensions = invoke(layoutDimensions, layout);
        int[] shape = dimensionsToInts(dimensions);
        int[] expected = frame ? RifeModelContract.frameShape()
                : RifeModelContract.timestepShape();
        RifeModelContract.TensorSpec spec =
                new RifeModelContract.TensorSpec(tensorName, dataType, shape);
        if (!RifeModelContract.FLOAT32.equalsIgnoreCase(spec.getDataType())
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
        if (dimensions instanceof List<?> values) {
            int[] result = new int[values.size()];
            for (int i = 0; i < values.size(); i++) {
                Object value = values.get(i);
                if (!(value instanceof Number number)) {
                    throw new IllegalStateException("LiteRT tensor dimension is not numeric");
                }
                long dimension = number.longValue();
                if (dimension < Integer.MIN_VALUE || dimension > Integer.MAX_VALUE
                        || number.doubleValue() != (double) dimension) {
                    throw new IllegalStateException("Tensor dimension is out of integer range");
                }
                result[i] = (int) dimension;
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
        outputBuffers = List.of();
        inputBuffers = List.of();
        closeQuietly(model, closeModel);
        closeQuietly(environment, closeEnvironment);
        model = null;
        environment = null;
    }

    private void closeBuffers(List<?> buffers) {
        if (closeBuffer == null || buffers == null) return;
        for (Object buffer : buffers) closeQuietly(buffer, closeBuffer);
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

    private static Class<?> loadOptionalClass(String name, ClassLoader loader) {
        try {
            return Class.forName(name, true, loader);
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameters) {
        if (type == null) return null;
        try {
            return type.getMethod(name, parameters);
        } catch (NoSuchMethodException | SecurityException unavailable) {
            return null;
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
        // Match the loader used by the client-side preflight. In Fabric, the
        // thread context loader may be a parent/system loader that cannot see
        // mod/launcher runtime classes even though the mod loader can.
        ClassLoader loader = RifeLiteRtCpuBackend.class.getClassLoader();
        return loader != null ? loader : Thread.currentThread().getContextClassLoader();
    }
}
