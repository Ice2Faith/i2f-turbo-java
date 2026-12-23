package i2f.environment.impl;

import i2f.environment.std.IEnvironment;

import java.util.function.Supplier;

/**
 * @author Ice2Faith
 * @date 2026/12/23 11:20
 * @desc
 */
@FunctionalInterface
public interface IEnvironmentProvider extends Supplier<IEnvironment> {
}
