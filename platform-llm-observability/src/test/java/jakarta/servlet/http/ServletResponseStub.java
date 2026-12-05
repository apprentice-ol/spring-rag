package jakarta.servlet.http;

/**
 * 测试替身，只借 {@code jakarta.servlet} 这个包名。
 *
 * <p>模块不依赖 Servlet API，切面按包名识别「Servlet 参数」（{@code TelemetryStepAspect#isServletType}）。
 * 这里定义一个落在该包里的接口，让测试能造出一个 Servlet 类型的参数。</p>
 */
public interface ServletResponseStub {
}
