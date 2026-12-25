package com.travel.planner.exception;

/** Client attempted to overwrite a trip revision newer than the one it edited. */
public class ConcurrentTripUpdateException extends RuntimeException {
    public ConcurrentTripUpdateException() {
        super("行程已被其他操作更新，请刷新后再保存");
    }
}
