package vn.rikkei.cinemabox.common;

/** Ném ra khi trạng thái hiện tại không cho phép thao tác (ví dụ huỷ vé đã huỷ). GlobalExceptionHandler chuyển thành 409 INVALID_STATE. */
public class InvalidStateException extends RuntimeException {

    public InvalidStateException(String message) {
        super(message);
    }
}
