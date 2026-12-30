package dfgg.catalog.item;

public record ItemDto(
        Long id,
        String name,
        String imageUrl
) {
    public static ItemDto of(Item item, String imageUrl) {
        return new ItemDto(
                item.getItemId(),
                item.getName().get("ko-KR"),
                imageUrl
        );
    }
}
