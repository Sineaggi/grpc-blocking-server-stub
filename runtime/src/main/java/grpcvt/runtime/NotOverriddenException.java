package grpcvt.runtime;

public final class NotOverriddenException extends RuntimeException {

  public static final NotOverriddenException INSTANCE = new NotOverriddenException();

  private NotOverriddenException() {
    super(null, null, false, false);
  }
}
