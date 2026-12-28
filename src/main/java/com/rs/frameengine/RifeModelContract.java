package com.rs.frameengine;

import java.util.List;
import java.util.Objects;

/**
 * Runtime-independent validator for the published RIFE 4.25 Lite "main"
 * signature. A concrete adapter must translate the runtime's real tensor
 * metadata into TensorSpec values and call validate() before accepting frames.
 */
public final class RifeModelContract {
    public static final String SIGNATURE = "main";
    public static final String FLOAT32 = "float32";
    private static final int[] FRAME_SHAPE = {1, 3, 256, 512};
    private static final int[] TIMESTEP_SHAPE = {1, 1, 1, 1};

    public static int[] frameShape() { return FRAME_SHAPE.clone(); }
    public static int[] timestepShape() { return TIMESTEP_SHAPE.clone(); }

    public static final class TensorSpec {
        private final String name;
        private final String dataType;
        private final int[] shape;

        public TensorSpec(String name, String dataType, int... shape) {
            this.name = Objects.requireNonNull(name, "name");
            this.dataType = Objects.requireNonNull(dataType, "dataType");
            this.shape = shape == null ? new int[0] : shape.clone();
        }

        public String getName() { return name; }
        public String getDataType() { return dataType; }
        public int[] getShape() { return shape.clone(); }
    }

    private RifeModelContract() {}

    public static void validate(List<TensorSpec> inputs, List<TensorSpec> outputs) {
        if (inputs == null || outputs == null || inputs.size() != 3 || outputs.size() != 1) {
            throw new IllegalArgumentException(
                    "RIFE signature must have exactly 3 inputs and 1 output");
        }
        require(inputs.get(0), "frame0", FRAME_SHAPE);
        require(inputs.get(1), "frame1", FRAME_SHAPE);
        require(inputs.get(2), "timestep", TIMESTEP_SHAPE);
        require(outputs.get(0), "interpolated_frame", FRAME_SHAPE);
    }

    private static void require(TensorSpec tensor, String expectedName, int[] expectedShape) {
        if (tensor == null) {
            throw new IllegalArgumentException("RIFE tensor metadata is missing: " + expectedName);
        }
        if (!expectedName.equals(tensor.name)) {
            throw new IllegalArgumentException("Unexpected RIFE tensor name: " + tensor.name);
        }
        if (!FLOAT32.equalsIgnoreCase(tensor.dataType)) {
            throw new IllegalArgumentException("RIFE tensor " + expectedName
                    + " must be float32, got " + tensor.dataType);
        }
        if (!java.util.Arrays.equals(expectedShape, tensor.shape)) {
            throw new IllegalArgumentException("RIFE tensor " + expectedName
                    + " has unexpected shape " + java.util.Arrays.toString(tensor.shape));
        }
    }

    public static void validateTimestep(float timestep) {
        if (!Float.isFinite(timestep) || timestep < 0.0f || timestep > 1.0f) {
            throw new IllegalArgumentException("RIFE timestep must be finite and in [0,1]");
        }
    }
}
