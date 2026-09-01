package io.github.sineaggi.grpc.bss.runtime;

import io.grpc.Status;
import io.grpc.StatusException;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;

public final class BlockingResponseWriter<RespT> {

  private final ServerCallStreamObserver<RespT> responseObserver;

  public BlockingResponseWriter(StreamObserver<RespT> responseObserver) {
    this.responseObserver = (ServerCallStreamObserver<RespT>) responseObserver;
  }

  public boolean write(RespT response) throws StatusException {
    if (responseObserver.isCancelled()) {
      return false;
    }
    try {
      responseObserver.onNext(response);
    } catch (RuntimeException e) {
      throw Status.fromThrowable(e).asException();
    }
    return true;
  }
}
